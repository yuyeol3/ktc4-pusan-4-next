package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.assistant.api.MemorySuggestion;
import com.ktc4.pusan4.judgment.domain.JudgmentRevision;
import com.ktc4.pusan4.judgment.domain.Question;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.judgment.domain.QuestionStatus;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.rule.RuleCardLoader;
import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.domain.UserMemoryRule;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 컴파일해 DB 에 저장한 기억 규칙을 질문 그룹으로 펼친다. */
class MemorySuggestionExpandTest {

    /** 실물 규칙 카드. 주말 카페(R-312)의 「개인」·「혼자작업」이 불가를 그대로 두는 답이다 */
    private static final RuleSet RULES = load();
    private static final List<String> CAFE_OPTIONS = List.of("업무미팅", "개인", "혼자작업");
    private static final List<String> TRAVEL_OPTIONS = List.of("업무 출장", "개인");
    private static final List<String> CONVENIENCE_OPTIONS = List.of("업무용", "개인");
    private static final UserMemory STARBUCKS = memory("스타벅스 센텀점은 거래처 미팅용", "스타벅스 센텀점은 거의 거래처 미팅할 때만 가");
    private static final UserMemory CAFES = memory("카페는 혼자 작업할 때 감", "카페는 보통 혼자 작업하러 가");

    private final QuestionGroup starbucks1 = cafe("스타벅스", "스타벅스 센텀점", 5_900);
    private final QuestionGroup starbucks2 = cafe("스타벅스", "스타벅스 센텀점", 6_400);
    private final QuestionGroup starbucksSeomyeon = cafe("스타벅스", "스타벅스 서면점", 5_500);
    private final QuestionGroup compose = cafe("컴포즈커피", "컴포즈커피 해운대점", 3_000);

    @Test
    void 가맹점을_집은_규칙은_그_가맹점에만_넓은_규칙은_나머지에_쓴다() {
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(CAFES, "혼자작업", null),
            rule(STARBUCKS, "업무미팅", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS, CAFES), List.of(starbucks1, starbucks2, compose), RULES);

        assertThat(out).extracting(MemorySuggestion::fact, MemorySuggestion::value, MemorySuggestion::broad, MemorySuggestion::count)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("카페는 혼자 작업할 때 감", "혼자작업", true, 1),
                org.assertj.core.groups.Tuple.tuple("스타벅스 센텀점은 거래처 미팅용", "업무미팅", false, 2));
        MemorySuggestion meeting = out.stream().filter(s -> !s.broad()).findFirst().orElseThrow();
        assertThat(meeting.quote()).isEqualTo("스타벅스 센텀점은 거의 거래처 미팅할 때만 가");
        assertThat(meeting.totalAmount()).isEqualTo(12_300);
    }

    @Test
    void 지점명을_말한_규칙은_정규화_이름이_같아도_다른_지점에_쓰지_않는다() {
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(STARBUCKS, "업무미팅", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS), List.of(starbucks1, starbucksSeomyeon), RULES);

        assertThat(out).hasSize(1);
        assertThat(out.getFirst().count()).isEqualTo(1);
        assertThat(out.getFirst().groups().getFirst().merchant()).isEqualTo("스타벅스 센텀점");
    }

    @Test
    void 별칭_키워드로_공식_상호명을_매칭한다() {
        UserMemory korail = memory("코레일은 전부 강의 출장", "코레일은 전부 강의 출장이야");
        QuestionGroup rail = group("TRAVEL_PURPOSE", "여비교통", "한국철도공사", "한국철도공사", TRAVEL_OPTIONS, 59_800);
        QuestionGroup taxi = group("TRAVEL_PURPOSE", "여비교통", "카카오T", "카카오T", TRAVEL_OPTIONS, 12_000);

        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            new UserMemoryRule(korail.id(), "TRAVEL_PURPOSE", "업무 출장", List.of("코레일", "한국철도공사"))
        ), List.of(korail), List.of(rail, taxi), RULES);

        assertThat(out).hasSize(1);
        assertThat(out.getFirst().count()).isEqualTo(1);
        assertThat(out.getFirst().groups().getFirst().merchant()).isEqualTo("한국철도공사");
    }

    @Test
    void 짧은_영문_키워드는_다른_영문_단어_일부에_오탐되지_않는다() {
        UserMemory cu = memory("CU 편의점은 개인 간식용", "CU 편의점은 개인 간식 살 때만 가");
        QuestionGroup cuStore = group("CONVENIENCE_PURPOSE", "편의점", "CU", "CU편의점 해운대", CONVENIENCE_OPTIONS, 4_500);
        QuestionGroup focus = group("CONVENIENCE_PURPOSE", "편의점", "Focus Studio", "Focus Studio", CONVENIENCE_OPTIONS, 9_000);

        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            new UserMemoryRule(cu.id(), "CONVENIENCE_PURPOSE", "개인", List.of("CU", "씨유"))
        ), List.of(cu), List.of(cuStore, focus), RULES);

        assertThat(out).hasSize(1);
        assertThat(out.getFirst().count()).isEqualTo(1);
        assertThat(out.getFirst().groups().getFirst().merchant()).isEqualTo("CU편의점 해운대");
    }

    @Test
    void 기억에_특정_가맹점_이름이_있으면_넓은_규칙으로_오적용하지_않는다() {
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(STARBUCKS, "업무미팅", null)
        ), List.of(STARBUCKS), List.of(starbucks1, compose), RULES);

        assertThat(out).isEmpty();
    }

    @Test
    void 같은_단계의_규칙끼리_답이_갈리면_그_그룹은_채우지_않는다() {
        UserMemory personal = memory("스타벅스 센텀점은 개인용", "스타벅스 센텀점은 사실 개인용이야");
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(STARBUCKS, "업무미팅", List.of("스타벅스 센텀점")),
            rule(personal, "개인", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS, personal), List.of(starbucks1), RULES);

        assertThat(out).isEmpty();
    }

    @Test
    void 없는_기억_선택지에_없는_값_업로드에_없는_가맹점의_규칙은_버린다() {
        UserMemory notMine = memory("남의 기억", "남의 기억이야 이건");
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(notMine, "업무미팅", null),
            rule(STARBUCKS, "가능", List.of("스타벅스 센텀점")),
            rule(STARBUCKS, "업무미팅", List.of("블루보틀 성수"))
        ), List.of(STARBUCKS), List.of(starbucks1, compose), RULES);

        assertThat(out).isEmpty();
    }

    @Test
    void 다른_질문_코드에는_쓰지_않는다() {
        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            new UserMemoryRule(STARBUCKS.id(), "RESTAURANT_PURPOSE", "업무미팅", null)
        ), List.of(STARBUCKS), List.of(starbucks1), RULES);

        assertThat(out).isEmpty();
    }

    @Test
    void 가맹점을_집은_개인_기억은_그_가맹점의_주말_소명_대기_질문도_채운다() {
        QuestionGroup weekend = weekendCafe("스타벅스 센텀점");
        QuestionGroup otherWeekend = weekendCafe("컴포즈커피 해운대점");

        List<MemorySuggestion> out = MemorySuggestionService.expand(List.of(
            rule(STARBUCKS, "개인", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS), List.of(starbucks1, weekend, otherWeekend), RULES);

        assertThat(out).hasSize(1);
        assertThat(out.getFirst().groups()).extracting(MemorySuggestion.Group::questionIds)
            .containsExactlyInAnyOrder(starbucks1.questionIds(), weekend.questionIds());
    }

    @Test
    void 불가를_푸는_기억이나_넓은_기억은_소명_대기_질문을_채우지_않는다() {
        QuestionGroup weekend = weekendCafe("스타벅스 센텀점");

        List<MemorySuggestion> meeting = MemorySuggestionService.expand(List.of(
            rule(STARBUCKS, "업무미팅", List.of("스타벅스 센텀점"))
        ), List.of(STARBUCKS), List.of(weekend), RULES);
        List<MemorySuggestion> broad = MemorySuggestionService.expand(List.of(
            rule(CAFES, "혼자작업", null)
        ), List.of(CAFES), List.of(weekend), RULES);

        assertThat(meeting).isEmpty();
        assertThat(broad).isEmpty();
    }

    private static RuleSet load() {
        try {
            return new RuleCardLoader().load(Path.of("..", "rules"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static QuestionGroup weekendCafe(String merchantRaw) {
        UUID transactionId = UUID.randomUUID();
        return new QuestionGroup(List.of(new Question(UUID.randomUUID(), UUID.randomUUID(), transactionId,
            "transaction:" + transactionId, "용도", "주말 카페 결제는 어떤 용도였나요?", CAFE_OPTIONS, QuestionStatus.PENDING,
            null, null, OffsetDateTime.parse("2026-12-09T10:00:00+09:00"), null,
            new JudgmentRevision.JudgedTransaction(LocalDate.parse("2026-07-04"), merchantRaw, merchantRaw.split(" ")[0], "카페", 7_000, 0),
            false, true, "WEEKEND_CAFE_PURPOSE")));
    }

    private static UserMemoryRule rule(UserMemory memory, String value, List<String> keywords) {
        return new UserMemoryRule(memory.id(), "CAFE_PURPOSE", value, keywords);
    }

    private static UserMemory memory(String fact, String quote) {
        OffsetDateTime now = OffsetDateTime.parse("2026-12-09T10:00:00+09:00");
        return new UserMemory(UUID.randomUUID(), fact, quote, now, now);
    }

    private static QuestionGroup cafe(String merchantNorm, String merchantRaw, long amount) {
        return group("CAFE_PURPOSE", "카페", merchantNorm, merchantRaw, CAFE_OPTIONS, amount);
    }

    private static QuestionGroup group(
        String code, String category, String merchantNorm, String merchantRaw, List<String> options, long amount
    ) {
        UUID transactionId = UUID.randomUUID();
        return new QuestionGroup(List.of(new Question(UUID.randomUUID(), UUID.randomUUID(), transactionId,
            "transaction:" + transactionId, "용도", "결제는 어떤 용도였나요?", options, QuestionStatus.PENDING,
            null, null, OffsetDateTime.parse("2026-12-09T10:00:00+09:00"), null,
            new JudgmentRevision.JudgedTransaction(LocalDate.parse("2026-07-01"), merchantRaw, merchantNorm, category, amount, 0),
            false, false, code)));
    }
}
