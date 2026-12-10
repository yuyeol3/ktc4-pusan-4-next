package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.assistant.api.MemorySuggestion;
import com.ktc4.pusan4.judgment.domain.JudgmentRevision;
import com.ktc4.pusan4.judgment.domain.Question;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.persistence.QuestionQueryService;
import com.ktc4.pusan4.memory.domain.MemoryRules;
import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.domain.UserMemoryRule;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import com.ktc4.pusan4.transaction.persistence.UploadBatchService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 기억으로 채운 답 (api.md 3.15, agent-secretary.md 3.2). 읽기만 한다. 적용은 POST /question-responses 에
 * source=MEMORY 와 memoryId 를 실어 사용자가 한다.
 *
 * <p>기억을 저장·수정할 때 컴파일해 DB 에 넣어 둔 {@link UserMemoryRule} 을 읽어 코드로 매칭한다.
 * 이미 컴파일된 기억만 있으면 질문 화면을 몇 번 열든, 새 업로드를 올리든 LLM 을 부르지 않는다(0토큰).
 * 이전 버전 기억이나 일시 실패로 미컴파일된 기억이 있을 때만 그 기억들만 한 번 컴파일한다.
 * 소명 대기 그룹은 불가 추정을 확정하는 답(예: 주말 식사 개인)으로만 채운다. 소명 대기 질문은 컴파일하지 않으므로,
 * 가맹점을 집은 기억의 답이 같은 종류(factType) 소명 대기 질문을 확정하는 값이면 그 질문에도 펼친다.
 */
@Service
public class MemorySuggestionService {

    private static final int MIN_KEYWORD_CHARS = 2;
    private static final Pattern ASCII_ALNUM = Pattern.compile("^[a-z0-9]+$");

    private final UploadBatchService batchService;
    private final QuestionQueryService queryService;
    private final UserMemoryService memoryService;
    private final MemoryRuleCompiler ruleCompiler;
    private final RuleSet ruleSet;

    MemorySuggestionService(
        UploadBatchService batchService,
        QuestionQueryService queryService,
        UserMemoryService memoryService,
        MemoryRuleCompiler ruleCompiler,
        RuleSet ruleSet
    ) {
        this.batchService = batchService;
        this.queryService = queryService;
        this.memoryService = memoryService;
        this.ruleCompiler = ruleCompiler;
        this.ruleSet = ruleSet;
    }

    /** 남의 업로드는 없는 업로드와 같은 404 다. 기억이나 답할 질문이 없으면 아무것도 부르지 않는다. */
    public List<MemorySuggestion> suggest(UUID userId, UUID batchId) {
        batchService.get(userId, batchId);
        List<UserMemory> memories = memoryService.list(userId);
        List<QuestionGroup> groups = QuestionGroup.group(queryService.findPending(userId, batchId));
        if (memories.isEmpty() || groups.isEmpty()) {
            return List.of();
        }
        List<UserMemory> uncompiled = memoryService.listUncompiled(userId);
        if (!uncompiled.isEmpty()) {
            ruleCompiler.compile(userId, uncompiled);
        }
        List<UserMemoryRule> rules = memoryService.listRules(
            userId, memories.stream().map(UserMemory::id).toList());
        return expand(rules, memories, groups, ruleSet);
    }

    /**
     * 컴파일된 규칙을 질문 그룹으로 펼친다. 가맹점을 집은 규칙이 넓은 규칙보다 먼저이고, 같은 단계의 규칙끼리 답이 갈리는 그룹은 뺀다.
     * 기억에 해당 질문 코드의 특정 가맹점 이름이 직접 나와 있으면 넓은 규칙(*)으로 오적용하지 않는다.
     */
    static List<MemorySuggestion> expand(
        List<UserMemoryRule> rules, List<UserMemory> memories, List<QuestionGroup> groups, RuleSet ruleSet
    ) {
        Map<UUID, UserMemory> memoryById = memories.stream()
            .collect(Collectors.toMap(UserMemory::id, Function.identity()));
        Map<String, String> factTypeByCode = ruleSet.compilableQuestions().stream()
            .collect(Collectors.toMap(item -> item.question().code(), item -> item.question().factType()));
        Matcher matcher = new Matcher(ruleSet, factTypeByCode);
        Map<String, List<QuestionGroup>> groupsByCode = groups.stream()
            .collect(Collectors.groupingBy(group -> group.questions().getFirst().code()));

        List<UserMemoryRule> valid = rules.stream()
            .filter(rule -> rule != null && memoryById.containsKey(rule.memoryId()) && rule.code() != null && rule.value() != null)
            .filter(rule -> !rule.broad()
                || !namesAnyMerchant(memoryById.get(rule.memoryId()), groupsByCode.getOrDefault(rule.code(), List.of())))
            .filter(rule -> groups.stream().anyMatch(group -> matcher.matches(rule, group)))
            .toList();

        Map<UserMemoryRule, List<QuestionGroup>> chosen = new LinkedHashMap<>();
        valid.forEach(rule -> chosen.put(rule, new ArrayList<>()));
        for (QuestionGroup group : groups) {
            List<UserMemoryRule> candidates = valid.stream().filter(rule -> matcher.matches(rule, group)).toList();
            List<UserMemoryRule> specific = candidates.stream().filter(rule -> !rule.broad()).toList();
            List<UserMemoryRule> tier = specific.isEmpty() ? candidates : specific;
            Set<String> values = tier.stream().map(UserMemoryRule::value).collect(Collectors.toSet());
            if (values.size() == 1) {
                chosen.get(tier.getFirst()).add(group);
            }
        }
        return chosen.entrySet().stream()
            .filter(entry -> !entry.getValue().isEmpty())
            .map(entry -> MemorySuggestion.of(memoryById.get(entry.getKey().memoryId()), entry.getKey().value(),
                entry.getKey().broad(), entry.getValue()))
            .toList();
    }

    /** 규칙이 그룹을 채우는지. 같은 질문 코드이거나, 가맹점을 집은 규칙이 같은 종류의 소명 대기 질문을 확정하는 답일 때다. */
    private record Matcher(RuleSet ruleSet, Map<String, String> factTypeByCode) {

        boolean matches(UserMemoryRule rule, QuestionGroup group) {
            Question first = group.questions().getFirst();
            if (!first.options().contains(rule.value()) || !group.bulkAnswerable(rule.value(), ruleSet)) {
                return false;
            }
            boolean sameQuestion = rule.code().equals(first.code());
            boolean confirmsPresumption = !group.bulkAnswerable() && !rule.broad()
                && first.factType().equals(factTypeByCode.get(rule.code()));
            if (!sameQuestion && !confirmsPresumption) {
                return false;
            }
            if (rule.broad()) {
                return true;
            }
            return group.questions().stream()
                .allMatch(question -> matchesAnyKeyword(question.transaction(), rule.merchantKeywords()));
        }
    }

    private static boolean matchesAnyKeyword(JudgmentRevision.JudgedTransaction tx, List<String> keywords) {
        return keywords != null && keywords.stream().anyMatch(keyword -> matchesKeyword(tx, keyword));
    }

    static boolean matchesKeyword(JudgmentRevision.JudgedTransaction tx, String keyword) {
        String kw = MemoryRules.norm(keyword).toLowerCase(Locale.ROOT);
        if (kw.length() < MIN_KEYWORD_CHARS) {
            return false;
        }
        String norm = MemoryRules.norm(tx.merchantNorm()).toLowerCase(Locale.ROOT);
        String raw = MemoryRules.norm(tx.merchantRaw()).toLowerCase(Locale.ROOT);
        if (ASCII_ALNUM.matcher(kw).matches()) {
            // 짧은 영숫자 상호(CU, KT, GS25 등)가 'Focus' 같은 다른 영문 상호 일부에 걸리지 않게 ASCII 경계를 본다.
            Pattern bounded = Pattern.compile("(?<![a-z0-9])" + Pattern.quote(kw) + "(?![a-z0-9])");
            return bounded.matcher(norm).find() || bounded.matcher(raw).find();
        }
        return norm.contains(kw) || raw.contains(kw);
    }

    /** 기억의 문장(fact·quote)에 이 질문 코드의 특정 가맹점 이름이 직접 들어 있는지. 넓은 규칙 오적용 방어용이다. */
    private static boolean namesAnyMerchant(UserMemory memory, List<QuestionGroup> codeGroups) {
        String said = MemoryRules.norm(memory.fact() + " " + memory.quote()).toLowerCase(Locale.ROOT);
        for (QuestionGroup group : codeGroups) {
            for (Question question : group.questions()) {
                JudgmentRevision.JudgedTransaction tx = question.transaction();
                String category = MemoryRules.norm(tx.merchantCategory()).toLowerCase(Locale.ROOT);
                if (mentionsMerchant(said, tx.merchantNorm(), category)
                    || mentionsMerchant(said, tx.merchantRaw(), category)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean mentionsMerchant(String said, String merchantName, String category) {
        String name = MemoryRules.norm(merchantName).toLowerCase(Locale.ROOT);
        if (name.length() < MIN_KEYWORD_CHARS || name.equals(category)) {
            return false;
        }
        if (ASCII_ALNUM.matcher(name).matches()) {
            return Pattern.compile("(?<![a-z0-9])" + Pattern.quote(name) + "(?![a-z0-9])").matcher(said).find();
        }
        return said.contains(name);
    }
}
