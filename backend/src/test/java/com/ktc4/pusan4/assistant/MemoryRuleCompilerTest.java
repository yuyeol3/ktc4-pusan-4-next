package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.judgment.domain.Gate;
import com.ktc4.pusan4.judgment.domain.QuestionSpec;
import com.ktc4.pusan4.judgment.domain.RuleCard;
import com.ktc4.pusan4.judgment.domain.RuleMatch;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.domain.Verdict;
import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.domain.UserMemoryRule;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MemoryRuleCompilerTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-09T12:00:00+09:00");

    private final RuleSet ruleSet = new RuleSet(List.of(
        card("R-300", Verdict.NEEDS_REVIEW, new QuestionSpec("CAFE_PURPOSE", "카페 용도는?", "용도", "transaction",
            List.of("업무미팅", "혼자작업", "개인"))),
        card("R-312", Verdict.UNAVAILABLE, new QuestionSpec("WEEKEND_CAFE_PURPOSE", "주말 카페", "용도", "transaction",
            List.of("업무미팅", "개인")))
    ));

    @Test
    void 검수_토큰_한도를_확인할_수_없으면_AI를_호출하지_않는다() {
        UserMemoryService memoryService = mock(UserMemoryService.class);
        AssistantTokenBudget tokenBudget = mock(AssistantTokenBudget.class);
        AssistantClient client = mock(AssistantClient.class);
        UserMemory mem = new UserMemory(UUID.randomUUID(), "카페는 혼자 작업", "카페는 보통 혼자 작업하러 가", NOW, NOW);
        doThrow(AssistantErrors.unavailable()).when(tokenBudget).check(USER_ID);

        new MemoryRuleCompiler(ruleSet, memoryService, tokenBudget, client).compile(USER_ID, List.of(mem));

        verify(client, never()).compileMemoryRules(any());
        verify(memoryService, never()).saveCompiledRules(any(), any(), any());
    }

    @Test
    void 검증되지_않은_AI_응답은_규칙으로_저장하지_않는다() {
        UserMemoryService memoryService = mock(UserMemoryService.class);
        AssistantClient client = mock(AssistantClient.class);
        UserMemory mem = new UserMemory(UUID.randomUUID(), "카페는 혼자 작업", "카페는 보통 혼자 작업하러 가", NOW, NOW);
        when(client.compileMemoryRules(any())).thenReturn(new MemoryCompileReply(List.of(
            new MemoryCompileReply.Rule(mem.id(), "CAFE_PURPOSE", "혼자작업", null)
        ), 300L, false, null));

        new MemoryRuleCompiler(ruleSet, memoryService, mock(AssistantTokenBudget.class), client)
            .compile(USER_ID, List.of(mem));

        verify(memoryService, never()).saveCompiledRules(any(), any(), any());
    }

    @Test
    void 소명_대기_카드는_컴파일_요청에서_빼고_무료_모델은_유료_한도에_세지_않는다() {
        UserMemoryService memoryService = mock(UserMemoryService.class);
        AssistantTokenBudget tokenBudget = mock(AssistantTokenBudget.class);
        AssistantClient client = mock(AssistantClient.class);
        UserMemory mem = new UserMemory(UUID.randomUUID(), "스타벅스 센텀점은 거래처 미팅용", "스타벅스 센텀점은 미팅할 때만 가", NOW, NOW);

        when(client.compileMemoryRules(any())).thenReturn(new MemoryCompileReply(List.of(
            new MemoryCompileReply.Rule(mem.id(), "CAFE_PURPOSE", "업무미팅", List.of(" 스타벅스 센텀점 ", "가")),
            new MemoryCompileReply.Rule(mem.id(), "WEEKEND_CAFE_PURPOSE", "업무미팅", null),
            new MemoryCompileReply.Rule(mem.id(), "CAFE_PURPOSE", "없는선택지", null)
        ), 420L, false, true));

        new MemoryRuleCompiler(ruleSet, memoryService, tokenBudget, client).compile(USER_ID, List.of(mem));

        ArgumentCaptor<MemoryCompileRequest> reqCaptor = ArgumentCaptor.forClass(MemoryCompileRequest.class);
        verify(client).compileMemoryRules(reqCaptor.capture());
        assertThat(reqCaptor.getValue().questions()).extracting(MemoryCompileRequest.QuestionKind::code)
            .containsExactly("CAFE_PURPOSE");
        verify(tokenBudget, never()).record(any(), any(Long.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<UserMemoryRule>> rulesCaptor = ArgumentCaptor.forClass(List.class);
        verify(memoryService).saveCompiledRules(eq(USER_ID), eq(List.of(mem)), rulesCaptor.capture());
        assertThat(rulesCaptor.getValue()).containsExactly(
            new UserMemoryRule(mem.id(), "CAFE_PURPOSE", "업무미팅", List.of("스타벅스 센텀점")));
    }

    @Test
    void 유료_폴백_모델이면_토큰을_한도에_기록한다() {
        UserMemoryService memoryService = mock(UserMemoryService.class);
        AssistantTokenBudget tokenBudget = mock(AssistantTokenBudget.class);
        AssistantClient client = mock(AssistantClient.class);
        UserMemory mem = new UserMemory(UUID.randomUUID(), "카페는 혼자 작업", "카페는 보통 혼자 작업하러 가", NOW, NOW);

        when(client.compileMemoryRules(any())).thenReturn(new MemoryCompileReply(List.of(), 300L, true, true));

        new MemoryRuleCompiler(ruleSet, memoryService, tokenBudget, client).compile(USER_ID, List.of(mem));

        verify(tokenBudget).record(USER_ID, 300L);
        verify(memoryService).saveCompiledRules(USER_ID, List.of(mem), List.of());
    }

    @Test
    void 컴파일이_실패하면_예외를_삼키고_미컴파일_상태를_유지한다() {
        UserMemoryService memoryService = mock(UserMemoryService.class);
        AssistantTokenBudget tokenBudget = mock(AssistantTokenBudget.class);
        AssistantClient client = mock(AssistantClient.class);
        UserMemory mem = new UserMemory(UUID.randomUUID(), "스타벅스 센텀점은 거래처 미팅용", "스타벅스 센텀점은 미팅할 때만 가", NOW, NOW);

        when(client.compileMemoryRules(any())).thenThrow(AssistantErrors.unavailable());

        new MemoryRuleCompiler(ruleSet, memoryService, tokenBudget, client).compile(USER_ID, List.of(mem));

        verify(memoryService, never()).saveCompiledRules(any(), any(), any());
        verify(tokenBudget, never()).record(any(), any(Long.class));
    }

    private static RuleCard card(String id, Verdict verdict, QuestionSpec question) {
        return new RuleCard(id, 1, Gate.G2, 100, RuleMatch.any(), verdict, null, List.of(), Map.of(), List.of(question));
    }
}
