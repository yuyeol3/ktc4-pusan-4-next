package com.ktc4.pusan4.integration;

import com.ktc4.pusan4.judgment.domain.Citation;
import com.ktc4.pusan4.judgment.domain.Gate;
import com.ktc4.pusan4.judgment.domain.JudgmentRun;
import com.ktc4.pusan4.judgment.domain.JudgmentRunStatus;
import com.ktc4.pusan4.judgment.domain.RuleCard;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.persistence.JudgmentRunService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 측정용(커밋하지 않음). JUDGMENT_BENCH=1 일 때만 돈다.
 * 판정 run 의 wall-clock 과 pg_stat_statements 쿼리별 DB 시간을 build/judgment-run-bench.txt 에 남긴다.
 * Testcontainers 기본 명령(fsync=off)을 덮어써서 커밋 비용이 실제처럼 잡히게 한다.
 */
@SpringBootTest
@Testcontainers
@EnabledIfEnvironmentVariable(named = "JUDGMENT_BENCH", matches = "1")
class JudgmentRunBenchmarkIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
        .withCommand("postgres",
            "-c", "shared_preload_libraries=pg_stat_statements",
            "-c", "pg_stat_statements.track=all",
            "-c", "pg_stat_statements.track_utility=on",
            "-c", "synchronous_commit=" + System.getenv().getOrDefault("BENCH_SYNC_COMMIT", "on"));

    private static final List<String> CATEGORIES = List.of(
        "카페", "음식점", "편의점", "온라인쇼핑", "음식배달", "해외SaaS", "국내SW", "통신", "수도광열",
        "여비교통", "차량", "도서", "교육", "광고", "사무용품", "의료", "금융", "지자체_과태료",
        "경찰청_범칙금", "조세", "PG_미상", "기타", "게임", "구독서비스", "여가", "미용", "생활용품"
    );
    private static final long[] AMOUNTS = {3_500, 6_500, 12_000, 33_000, 55_000, 120_000, 480_000, 1_200_000};
    private static final Set<JudgmentRunStatus> FINISHED = Set.of(
        JudgmentRunStatus.COMPLETED, JudgmentRunStatus.PARTIAL_FAILED, JudgmentRunStatus.FAILED
    );

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JudgmentRunService runService;

    @Autowired
    private RuleSet ruleSet;

    @Test
    void measure() throws IOException {
        jdbcTemplate.execute("create extension if not exists pg_stat_statements");
        insertCitedStatutes();
        StringBuilder report = new StringBuilder();
        report.append("select 1 round trip: ").append(roundTripMicros()).append(" µs\n\n");

        String sizes = System.getenv().getOrDefault("BENCH_SIZES", "275,3000");
        for (String size : sizes.split(",")) {
            report.append(measureRun(Integer.parseInt(size.trim())));
        }
        Path out = Path.of("build/judgment-run-bench.txt");
        Files.writeString(out, report);
        System.out.println(report);
    }

    private String measureRun(int size) {
        UUID userId = insertUser();
        UUID batchId = insertBatch(userId);
        UUID contextId = insertContext(userId);
        insertTransactions(userId, batchId, size);

        jdbcTemplate.execute("select pg_stat_statements_reset()");
        Instant begin = Instant.now();
        JudgmentRun created = runService.create(userId, batchId, contextId);
        JudgmentRun finished = awaitFinished(userId, created.id());
        long wallMs = Duration.between(begin, Instant.now()).toMillis();

        StringBuilder out = new StringBuilder();
        out.append("=== ").append(size).append("건 ===\n")
            .append("status=").append(finished.status())
            .append(" processed=").append(finished.processedCount())
            .append(" failed=").append(finished.failedCount())
            .append(" wall=").append(wallMs).append("ms\n");
        // 바꾸기 전후 결과가 같은지 비교한다
        out.append("결과: ").append(jdbcTemplate.queryForList("""
            select j.verdict, count(*) as n, sum(j.final_amount) as amount,
                   (select count(*) from judgment_citation c join judgment j2 on j2.id = c.judgment_id
                      join transaction t2 on t2.id = j2.transaction_id where t2.batch_id = ? and j2.verdict = j.verdict) as citations,
                   (select count(*) from question_queue q join judgment j3 on j3.id = q.judgment_id
                      join transaction t3 on t3.id = j3.transaction_id where t3.batch_id = ? and j3.verdict = j.verdict) as questions
            from judgment j join transaction t on t.id = j.transaction_id
            where t.batch_id = ? group by j.verdict order by j.verdict
            """, batchId, batchId, batchId)).append('\n');

        Map<String, Object> total = jdbcTemplate.queryForMap("""
            select sum(calls) as calls, round(sum(total_exec_time)::numeric, 1) as exec_ms
            from pg_stat_statements
            where query not like '%pg_stat_statements%'
            """);
        out.append("DB 전체: calls=").append(total.get("calls"))
            .append(" (건당 ").append(((Number) total.get("calls")).longValue() / Math.max(size, 1)).append(")")
            .append(" exec=").append(total.get("exec_ms")).append("ms\n");
        // FK 검사용 내부 쿼리(FOR KEY SHARE)는 서버 안에서 돌아 왕복이 없다.
        Map<String, Object> client = jdbcTemplate.queryForMap("""
            select sum(calls) as calls from pg_stat_statements
            where query not like '%pg_stat_statements%' and query not like '%FOR KEY SHARE%'
            """);
        out.append("클라이언트 문장(왕복): ").append(client.get("calls"))
            .append(" (건당 ").append(((Number) client.get("calls")).longValue() / Math.max(size, 1)).append(")\n");
        jdbcTemplate.queryForList("""
            select query, calls, round(total_exec_time::numeric, 1) as total_ms from pg_stat_statements
            where upper(query) in ('COMMIT', 'BEGIN', 'ROLLBACK')
            """).forEach(row -> out.append(row.get("query")).append(": calls=").append(row.get("calls"))
                .append(" total=").append(row.get("total_ms")).append("ms\n"));
        out.append('\n');

        out.append(String.format("%8s %10s %9s %8s  %s%n", "calls", "total_ms", "mean_ms", "rows", "query"));
        jdbcTemplate.queryForList("""
            select calls, round(total_exec_time::numeric, 1) as total_ms,
                   round(mean_exec_time::numeric, 3) as mean_ms, rows,
                   regexp_replace(query, '\\s+', ' ', 'g') as query
            from pg_stat_statements
            where query not like '%pg_stat_statements%'
            order by total_exec_time desc
            limit 25
            """).forEach(row -> out.append(String.format("%8s %10s %9s %8s  %s%n",
                row.get("calls"), row.get("total_ms"), row.get("mean_ms"), row.get("rows"),
                abbreviate((String) row.get("query")))));
        return out.append('\n').toString();
    }

    private long roundTripMicros() {
        int n = 2_000;
        for (int i = 0; i < 200; i++) {
            jdbcTemplate.queryForObject("select 1", Integer.class);
        }
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            jdbcTemplate.queryForObject("select 1", Integer.class);
        }
        return (System.nanoTime() - start) / n / 1_000;
    }

    private void insertCitedStatutes() {
        Set<String> statuteIds = new TreeSet<>();
        for (Gate gate : Gate.values()) {
            for (RuleCard card : ruleSet.get(gate)) {
                card.citations().stream().map(Citation::statuteId).forEach(statuteIds::add);
            }
        }
        for (String statuteId : statuteIds) {
            jdbcTemplate.update("""
                insert into statute_version(
                    statute_id, doc_type, hierarchy, effective_from, body, body_hash,
                    doc_id, unit_level, title, source_url
                ) values (?, '법령', '법률', '2020-01-01', '원문', 'hash', 'DOC', '호', ?, 'https://law.go.kr/test')
                on conflict do nothing
                """, statuteId, statuteId);
        }
    }

    private void insertTransactions(UUID userId, UUID batchId, int size) {
        List<Object[]> rows = new ArrayList<>(size);
        LocalDate first = LocalDate.of(2025, 1, 1);
        for (int i = 0; i < size; i++) {
            UUID id = UUID.randomUUID();
            String category = CATEGORIES.get(i % CATEGORIES.size());
            rows.add(new Object[]{
                id, batchId, userId, first.plusDays(i % 365), "가맹점" + i, "가맹점" + i, category,
                AMOUNTS[i % AMOUNTS.length], id.toString()
            });
        }
        jdbcTemplate.batchUpdate("""
            insert into transaction(
                id, batch_id, user_id, approved_at, merchant_raw, merchant_norm, merchant_category,
                amount, natural_key, source_status, user_inclusion, classification_status
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'JUDGEABLE', 'AUTO', 'CLASSIFIED')
            """, rows);
    }

    private JudgmentRun awaitFinished(UUID userId, UUID runId) {
        Instant deadline = Instant.now().plus(Duration.ofMinutes(15));
        while (Instant.now().isBefore(deadline)) {
            JudgmentRun run = runService.get(userId, runId);
            if (FINISHED.contains(run.status())) {
                return run;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("run " + runId + " did not finish in time");
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("insert into app_user(id, email) values (?, ?)", id, id + "@example.com");
        return id;
    }

    private UUID insertBatch(UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
            insert into upload_batch(id, user_id, source_type, card_issuer, period_start, period_end, file_hash)
            values (?, ?, '승인내역', '국민', '2025-01-01', '2025-12-31', ?)
            """, id, ownerId, id.toString());
        return id;
    }

    private UUID insertContext(UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
            insert into user_context(
                id, user_id, industry_code, prev_year_revenue, business_open_date,
                bookkeeping_duty, has_employee, version
            ) values (?, ?, '940909', 30000000, '2023-01-01', '간편장부', false, 1)
            """, id, ownerId);
        return id;
    }

    private static String abbreviate(String query) {
        return query.length() > 160 ? query.substring(0, 160) + "…" : query;
    }
}
