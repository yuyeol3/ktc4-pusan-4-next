package com.ktc4.pusan4.judgment.domain;

import com.ktc4.pusan4.judgment.rule.RuleCardLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 측정용(커밋하지 않음). 실제 rules/ 로 DB 없이 엔진만 1만 건 돌린다. JUDGMENT_BENCH=1 일 때만. */
@EnabledIfEnvironmentVariable(named = "JUDGMENT_BENCH", matches = "1")
class EngineTimingTest {

    private static final List<String> CATEGORIES = List.of(
        "카페", "음식점", "편의점", "온라인쇼핑", "음식배달", "해외SaaS", "국내SW", "통신", "수도광열",
        "여비교통", "차량", "도서", "교육", "광고", "사무용품", "의료", "금융", "지자체_과태료",
        "경찰청_범칙금", "조세", "PG_미상", "기타", "게임", "구독서비스", "여가", "미용", "생활용품"
    );
    private static final long[] AMOUNTS = {3_500, 6_500, 12_000, 33_000, 55_000, 120_000, 480_000, 1_200_000};

    @Test
    void measure() throws Exception {
        RuleSet rules = new RuleCardLoader().load(Path.of("..", "rules"));
        UserContext context = new UserContext("940909", false, null);
        List<TransactionInput> inputs = new ArrayList<>();
        LocalDate first = LocalDate.of(2025, 1, 1);
        for (int i = 0; i < 10_000; i++) {
            inputs.add(new TransactionInput(UUID.randomUUID(), first.plusDays(i % 365), "가맹점" + i, "가맹점" + i,
                CATEGORIES.get(i % CATEGORIES.size()), AMOUNTS[i % AMOUNTS.length]));
        }
        for (int round = 1; round <= 5; round++) {
            long start = System.nanoTime();
            int questions = 0;
            for (TransactionInput input : inputs) {
                questions += JudgmentEngine.judge(input, context, List.of(), rules, Set.of()).questions().size();
            }
            System.out.printf("round %d: 10,000건 %d ms (questions %d)%n", round, (System.nanoTime() - start) / 1_000_000, questions);
        }
    }
}
