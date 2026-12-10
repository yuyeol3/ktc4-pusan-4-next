package com.ktc4.pusan4.judgment.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;

/**
 * 일괄 답의 범위. 「주말 김밥천국은 개인」처럼 사용자가 요일·기간·금액으로 좁혀 말한 답을 그 범위에만 넣는다(api.md 3.11).
 * 답은 그룹(groupKey)마다 하나라 그룹의 거래가 모두 범위 안일 때만 그 그룹을 담는다. 걸친 그룹은 뺀다.
 * 값이 null 인 조건은 보지 않는다.
 */
public record QuestionScope(Days days, LocalDate from, LocalDate to, Long minAmount, Long maxAmount) {

    public static final QuestionScope ALL = new QuestionScope(null, null, null, null, null);

    public enum Days { WEEKEND, WEEKDAY }

    public boolean covers(QuestionGroup group) {
        return group.questions().stream().allMatch(question ->
            covers(question.transaction().approvedAt(), question.transaction().amount()));
    }

    private boolean covers(LocalDate day, long amount) {
        boolean weekend = day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
        return (days == null || weekend == (days == Days.WEEKEND))
            && (from == null || !day.isBefore(from))
            && (to == null || !day.isAfter(to))
            && (minAmount == null || amount >= minAmount)
            && (maxAmount == null || amount <= maxAmount);
    }
}
