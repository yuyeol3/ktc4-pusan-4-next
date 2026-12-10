package com.ktc4.pusan4.judgment.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 남은 질문을 질문 코드, 가맹점(merchantNorm), 소명 대기 여부별로 센 한 줄 (api.md 3.9 질문 집계).
 * 비서가 질문이 많아도 페이지를 넘기지 않고 묶어서 묻게 하려는 것이다.
 *
 * @param groupCount 질문 그룹 수
 * @param awaiting   소명 대기 거래의 질문이 섞인 그룹들이다. confirmingValues 밖의 답은 건마다 받는다
 * @param confirmingValues awaiting 이어도 한꺼번에 답할 수 있는 값. 불가 추정을 확정하는 답이다(RuleSet.confirmingValues)
 */
public record QuestionSummary(
    String code,
    String factType,
    String questionText,
    List<String> options,
    String merchant,
    int groupCount,
    int questionCount,
    long totalAmount,
    boolean awaiting,
    List<String> confirmingValues
) {

    /** 건수가 많은 순, 같으면 금액이 큰 순, 그다음 가맹점 이름 순. */
    public static List<QuestionSummary> of(List<QuestionGroup> groups, RuleSet rules) {
        Map<List<Object>, List<QuestionGroup>> byKey = new LinkedHashMap<>();
        groups.forEach(group -> byKey.computeIfAbsent(
            List.of(group.questions().getFirst().code(), group.merchant(), !group.bulkAnswerable()),
            key -> new ArrayList<>()).add(group));
        return byKey.values().stream()
            .map(row -> row(row, rules))
            .sorted(Comparator.comparingInt(QuestionSummary::questionCount).reversed()
                .thenComparing(Comparator.comparingLong(QuestionSummary::totalAmount).reversed())
                .thenComparing(QuestionSummary::merchant))
            .toList();
    }

    private static QuestionSummary row(List<QuestionGroup> groups, RuleSet rules) {
        Question first = groups.getFirst().questions().getFirst();
        return new QuestionSummary(first.code(), first.factType(), first.questionText(), first.options(),
            groups.getFirst().merchant(), groups.size(),
            groups.stream().mapToInt(QuestionGroup::count).sum(),
            groups.stream().mapToLong(QuestionGroup::totalAmount).sum(),
            !groups.getFirst().bulkAnswerable(), groups.getFirst().confirmingValues(rules));
    }
}
