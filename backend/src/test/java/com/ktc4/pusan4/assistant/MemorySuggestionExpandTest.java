package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.assistant.api.MemorySuggestion;
import com.ktc4.pusan4.judgment.domain.JudgmentRevision;
import com.ktc4.pusan4.judgment.domain.Question;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.judgment.domain.QuestionStatus;
import com.ktc4.pusan4.memory.domain.UserMemory;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 모델이 낸 적용 규칙을 질문 그룹으로 펼친다. 모델 출력은 그대로 믿지 않는다. */
class MemorySuggestionExpandTest {

    private static final List<String> CAFE_OPTIONS = List.of("업무미팅", "개인", "혼자작업");
    private static final UserMemory STARBUCKS = memory("스타벅스 센텀점은 거래처 미팅용", "스타벅스 센텀점은 거의 거래처 미팅할 때만 가");
    private static final UserMemory CAFES = memory("카페는 혼자 작업할 때 감", "카페는 보통 혼자 작업하러 가");

    private final QuestionGroup starbucks1 = cafe("스타벅스 센텀점", 5_900);
    private final QuestionGroup starbucks2 = cafe("스타벅스 센텀점", 6_400);
    private final QuestionGroup compose = cafe("컴포즈커피 해운대점", 3_000);

    @Test
    void 가맹점을_집은_규칙은_그_가맹점에만_넓은_규칙은_나머지에_쓴다() {
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(CAFES, "혼자작업", null),
            rule(STARBUCKS, "업무미팅", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS, CAFES), List.of(starbucks1, starbucks2, compose));

        assertThat(out).extracting(MemorySuggestion::fact, MemorySuggestion::value, MemorySuggestion::broad, MemorySuggestion::count)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("카페는 혼자 작업할 때 감", "혼자작업", true, 1),
                org.assertj.core.groups.Tuple.tuple("스타벅스 센텀점은 거래처 미팅용", "업무미팅", false, 2));
        MemorySuggestion meeting = out.stream().filter(s -> !s.broad()).findFirst().orElseThrow();
        assertThat(meeting.quote()).isEqualTo("스타벅스 센텀점은 거의 거래처 미팅할 때만 가");
        assertThat(meeting.totalAmount()).isEqualTo(12_300);
    }

    @Test
    void 같은_단계의_규칙끼리_답이_갈리면_그_그룹은_채우지_않는다() {
        UserMemory personal = memory("스타벅스 센텀점은 개인용", "스타벅스 센텀점은 사실 개인용이야");
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(STARBUCKS, "업무미팅", List.of("스타벅스 센텀점")),
            rule(personal, "개인", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS, personal), List.of(starbucks1));

        assertThat(out).isEmpty();
    }

    @Test
    void 없는_기억_선택지에_없는_값_업로드에_없는_가맹점의_규칙은_버린다() {
        UserMemory notMine = memory("남의 기억", "남의 기억이야 이건");
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(notMine, "업무미팅", null),
            rule(STARBUCKS, "가능", List.of("스타벅스 센텀점")),
            rule(STARBUCKS, "업무미팅", List.of("블루보틀 성수"))
        ), List.of(STARBUCKS), List.of(starbucks1, compose));

        assertThat(out).isEmpty();
    }

    @Test
    void 다른_질문_코드에는_쓰지_않는다() {
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            new MemoryRulesReply.Rule(STARBUCKS.id(), "RESTAURANT_PURPOSE", "업무미팅", null)
        ), List.of(STARBUCKS), List.of(starbucks1));

        assertThat(out).isEmpty();
    }

    private static MemoryRulesReply.Rule rule(UserMemory memory, String value, List<String> merchants) {
        return new MemoryRulesReply.Rule(memory.id(), "CAFE_PURPOSE", value, merchants);
    }

    private static UserMemory memory(String fact, String quote) {
        OffsetDateTime now = OffsetDateTime.parse("2026-12-09T10:00:00+09:00");
        return new UserMemory(UUID.randomUUID(), fact, quote, now, now);
    }

    private static QuestionGroup cafe(String merchant, long amount) {
        UUID transactionId = UUID.randomUUID();
        return new QuestionGroup(List.of(new Question(UUID.randomUUID(), UUID.randomUUID(), transactionId,
            "transaction:" + transactionId, "용도", "이 카페 결제는 어떤 용도였나요?", CAFE_OPTIONS, QuestionStatus.PENDING,
            null, null, OffsetDateTime.parse("2026-12-09T10:00:00+09:00"), null,
            new JudgmentRevision.JudgedTransaction(LocalDate.parse("2026-07-01"), merchant, merchant, "카페", amount, 0),
            false, false, "CAFE_PURPOSE")));
    }
}
