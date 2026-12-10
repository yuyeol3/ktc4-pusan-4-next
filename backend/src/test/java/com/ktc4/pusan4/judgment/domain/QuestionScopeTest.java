package com.ktc4.pusan4.judgment.domain;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static com.ktc4.pusan4.judgment.domain.QuestionFixtures.question;
import static com.ktc4.pusan4.judgment.domain.QuestionFixtures.uuid;
import static org.assertj.core.api.Assertions.assertThat;

class QuestionScopeTest {

    private static final Question FRIDAY = question(1, uuid(101), LocalDate.parse("2025-10-10"), 5_000L, QuestionStatus.PENDING);
    private static final Question SATURDAY = question(2, uuid(102), LocalDate.parse("2025-10-11"), 12_000L, QuestionStatus.PENDING);
    private static final Question SUNDAY = question(3, uuid(103), LocalDate.parse("2025-10-12"), 8_000L, QuestionStatus.PENDING);

    @Test
    void days_split_saturday_and_sunday_from_the_weekdays() {
        QuestionScope weekend = new QuestionScope(QuestionScope.Days.WEEKEND, null, null, null, null);
        QuestionScope weekday = new QuestionScope(QuestionScope.Days.WEEKDAY, null, null, null, null);

        assertThat(List.of(SATURDAY, SUNDAY)).allSatisfy(q -> assertThat(weekend.covers(group(q))).isTrue());
        assertThat(weekend.covers(group(FRIDAY))).isFalse();
        assertThat(weekday.covers(group(FRIDAY))).isTrue();
        assertThat(weekday.covers(group(SUNDAY))).isFalse();
    }

    @Test
    void dates_and_amounts_are_inclusive_and_null_means_no_condition() {
        QuestionScope range = new QuestionScope(null, LocalDate.parse("2025-10-11"), LocalDate.parse("2025-10-12"), 8_000L, 12_000L);

        assertThat(range.covers(group(SATURDAY))).isTrue();
        assertThat(range.covers(group(SUNDAY))).isTrue();
        assertThat(range.covers(group(FRIDAY))).isFalse();
        assertThat(QuestionScope.ALL.covers(group(FRIDAY))).isTrue();
    }

    @Test
    void a_group_is_covered_only_when_every_transaction_is_inside() {
        // 답은 그룹마다 하나라 범위에 걸친 그룹은 뺀다
        QuestionScope weekend = new QuestionScope(QuestionScope.Days.WEEKEND, null, null, null, null);

        assertThat(weekend.covers(new QuestionGroup(List.of(SATURDAY, SUNDAY)))).isTrue();
        assertThat(weekend.covers(new QuestionGroup(List.of(FRIDAY, SATURDAY)))).isFalse();
    }

    private static QuestionGroup group(Question question) {
        return new QuestionGroup(List.of(question));
    }
}
