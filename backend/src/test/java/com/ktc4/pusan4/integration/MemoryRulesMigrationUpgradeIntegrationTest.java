package com.ktc4.pusan4.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 검증 없이 저장된 기억 규칙만 재생성하고, 원문과 이미 적용한 답은 보존한다. */
@Testcontainers
class MemoryRulesMigrationUpgradeIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void invalidates_unverified_cache_without_changing_memories_or_answers() {
        flyway(MigrationVersion.fromVersion("25")).migrate();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        UUID userId = UUID.randomUUID();
        UUID batchId = UUID.randomUUID();
        UUID memoryId = UUID.randomUUID();
        UUID factId = UUID.randomUUID();
        String quote = "프로젝터는 강의 준비에만 써";
        jdbc.update("insert into app_user(id, email) values (?, ?)", userId, userId + "@example.com");
        jdbc.update("""
            insert into upload_batch(id, user_id, source_type, card_issuer, period_start, period_end, file_hash)
            values (?, ?, '승인내역', '국민', '2026-01-01', '2026-01-31', ?)
            """, batchId, userId, batchId.toString());
        jdbc.update("""
            insert into user_memory(id, user_id, fact, quote, rules_compiled_at) values (?, ?, ?, ?, now())
            """, memoryId, userId, quote, quote);
        jdbc.update("""
            insert into user_memory_rule(id, memory_id, question_code, answer_value)
            values (?, ?, 'SHOPPING_ITEM_PURPOSE', '업무용')
            """, UUID.randomUUID(), memoryId);
        jdbc.update("""
            insert into user_fact(id, user_id, batch_id, scope_key, fact_type, value, version, source, evidence)
            values (?, ?, ?, 'transaction:fixture', '용도', '{"value":"업무용"}', 1, 'MEMORY', ?)
            """, factId, userId, batchId, quote);

        flyway(MigrationVersion.LATEST).migrate();

        assertThat(jdbc.queryForObject("select count(*) from user_memory_rule", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select rules_compiled_at from user_memory where id = ?", Object.class, memoryId))
            .isNull();
        assertThat(jdbc.queryForObject("select quote from user_memory where id = ?", String.class, memoryId))
            .isEqualTo(quote);
        assertThat(jdbc.queryForMap("select value->>'value' as answer, evidence from user_fact where id = ?", factId))
            .containsEntry("answer", "업무용").containsEntry("evidence", quote);
    }

    private static Flyway flyway(MigrationVersion target) {
        return Flyway.configure()
            .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
            .target(target).load();
    }
}
