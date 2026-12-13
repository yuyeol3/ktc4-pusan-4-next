package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.judgment.domain.QuestionSpec;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.memory.domain.MemoryRules;
import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.domain.UserMemoryRule;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 기억을 저장·수정 시점에 한 번만 질문 적용 규칙으로 컴파일해 DB 에 저장한다(docs/agent-secretary.md 3.2).
 * 컴파일 호출이 실패해도 예외를 올리지 않고 {@code rules_compiled_at} 을 비워 두어 다음 조회 시 한 번 다시 시도한다(QR-4).
 */
@Component
class MemoryRuleCompiler {

    private static final Logger log = LoggerFactory.getLogger(MemoryRuleCompiler.class);
    private static final int MAX_KEYWORDS = 5;
    private static final int MIN_KEYWORD_CHARS = 2;

    private final RuleSet ruleSet;
    private final UserMemoryService memoryService;
    private final AssistantTokenBudget tokenBudget;
    private final AssistantClient client;

    MemoryRuleCompiler(
        RuleSet ruleSet,
        UserMemoryService memoryService,
        AssistantTokenBudget tokenBudget,
        AssistantClient client
    ) {
        this.ruleSet = ruleSet;
        this.memoryService = memoryService;
        this.tokenBudget = tokenBudget;
        this.client = client;
    }

    void compile(UUID userId, List<UserMemory> memories) {
        if (memories == null || memories.isEmpty()) {
            return;
        }
        List<RuleSet.CompilableQuestion> compilable = ruleSet.compilableQuestions();
        if (compilable.isEmpty()) {
            return;
        }
        List<QuestionSpec> specs = compilable.stream().map(RuleSet.CompilableQuestion::question).toList();
        try {
            tokenBudget.check(userId);
            MemoryCompileReply reply = client.compileMemoryRules(new MemoryCompileRequest(
                memories.stream().map(m -> new MemoryCompileRequest.Memory(m.id(), m.fact(), m.quote())).toList(),
                compilable.stream().map(c -> new MemoryCompileRequest.QuestionKind(
                    c.question().code(), c.categories(), c.question().factType(),
                    c.question().text(), c.question().options())).toList()));
            if (reply == null) {
                return;
            }
            long billable = reply.billableTokens();
            if (billable > 0) {
                tokenBudget.record(userId, billable);
            }
            // 배포 중 구버전 AI 가 응답하면 검증하지 않은 캐시를 다시 만들지 않는다.
            if (!Boolean.TRUE.equals(reply.verified())) {
                log.warn("기억 규칙 검증을 지원하지 않는 AI 응답 (다음 조회 시 재시도)");
                return;
            }
            List<UserMemoryRule> valid = sanitize(reply.rules(), memories, specs);
            memoryService.saveCompiledRules(userId, memories, valid);
        } catch (RuntimeException e) {
            // 기억 내용은 로그에 남기지 않는다. 실패하면 미컴파일 상태로 남겨 다음 조회 시 재시도한다.
            log.warn("기억 규칙 컴파일 실패 (다음 조회 시 재시도): {}", e.getMessage());
        }
    }

    private static List<UserMemoryRule> sanitize(
        List<MemoryCompileReply.Rule> rawRules, List<UserMemory> memories, List<QuestionSpec> specs
    ) {
        if (rawRules == null || rawRules.isEmpty()) {
            return List.of();
        }
        Set<UUID> memoryIds = memories.stream().map(UserMemory::id).collect(Collectors.toSet());
        Map<String, QuestionSpec> specByCode = specs.stream()
            .collect(Collectors.toMap(QuestionSpec::code, Function.identity()));
        return rawRules.stream()
            .filter(rule -> rule != null && rule.memoryId() != null && memoryIds.contains(rule.memoryId()))
            .filter(rule -> rule.code() != null && rule.value() != null)
            .map(rule -> validate(rule, specByCode.get(rule.code())))
            .filter(rule -> rule != null)
            .distinct()
            .toList();
    }

    private static UserMemoryRule validate(MemoryCompileReply.Rule rule, QuestionSpec spec) {
        if (spec == null || !spec.options().contains(rule.value())) {
            return null;
        }
        if (rule.merchantKeywords() == null) {
            return new UserMemoryRule(rule.memoryId(), rule.code(), rule.value(), null);
        }
        List<String> keywords = rule.merchantKeywords().stream()
            .filter(k -> k != null && !k.isBlank())
            .map(String::strip)
            .filter(k -> MemoryRules.norm(k).length() >= MIN_KEYWORD_CHARS)
            .distinct()
            .limit(MAX_KEYWORDS)
            .toList();
        if (keywords.isEmpty()) {
            return null;
        }
        return new UserMemoryRule(rule.memoryId(), rule.code(), rule.value(), keywords);
    }
}
