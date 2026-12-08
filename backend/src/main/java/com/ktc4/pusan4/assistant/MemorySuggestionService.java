package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.assistant.api.MemorySuggestion;
import com.ktc4.pusan4.judgment.domain.Question;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.judgment.persistence.QuestionQueryService;
import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import com.ktc4.pusan4.transaction.persistence.UploadBatchService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 기억으로 채운 답 (api.md 3.15, agent-secretary.md 3.2). 읽기만 한다. 적용은 POST /question-responses 에
 * source=MEMORY 와 memoryId 를 실어 사용자가 한다.
 *
 * <p>어느 기억을 어느 질문에 쓸지는 AI 서버의 모델이 정하고(적용 규칙), 규칙을 질문 그룹으로 펼치는 일은 여기서 한다.
 * 그래서 업로드가 커도 모델 호출은 한 번이다. 소명 대기 그룹은 모델에 보내지도 않는다(C-5).
 */
@Service
public class MemorySuggestionService {

    private final UploadBatchService batchService;
    private final QuestionQueryService queryService;
    private final UserMemoryService memoryService;
    private final AssistantTokenBudget tokenBudget;
    private final AssistantClient client;

    MemorySuggestionService(
        UploadBatchService batchService,
        QuestionQueryService queryService,
        UserMemoryService memoryService,
        AssistantTokenBudget tokenBudget,
        AssistantClient client
    ) {
        this.batchService = batchService;
        this.queryService = queryService;
        this.memoryService = memoryService;
        this.tokenBudget = tokenBudget;
        this.client = client;
    }

    /** 남의 업로드는 없는 업로드와 같은 404 다. 기억이나 답할 질문이 없으면 모델을 부르지 않는다. */
    public List<MemorySuggestion> suggest(UUID userId, UUID batchId) {
        batchService.get(userId, batchId);
        List<UserMemory> memories = memoryService.list(userId);
        List<QuestionGroup> groups = QuestionGroup.group(queryService.findPending(userId, batchId)).stream()
            .filter(QuestionGroup::bulkAnswerable)
            .toList();
        if (memories.isEmpty() || groups.isEmpty()) {
            return List.of();
        }
        tokenBudget.check(userId);
        MemoryRulesReply reply = client.memoryRules(new MemoryRulesRequest(
            memories.stream().map(memory -> new MemoryRulesRequest.Memory(memory.id(), memory.fact(), memory.quote())).toList(),
            kinds(groups)));
        tokenBudget.record(userId, reply.usedTokens());
        return expand(reply.rules() == null ? List.of() : reply.rules(), memories, groups);
    }

    /** 질문 종류(질문 코드)마다 한 줄. 같은 코드는 같은 카드의 질문이라 문구와 선택지가 같다. */
    private static List<MemoryRulesRequest.QuestionKind> kinds(List<QuestionGroup> groups) {
        Map<String, List<Question>> byCode = groups.stream()
            .flatMap(group -> group.questions().stream())
            .collect(Collectors.groupingBy(Question::code, LinkedHashMap::new, Collectors.toList()));
        return byCode.values().stream().map(questions -> {
            Question first = questions.getFirst();
            Map<String, String> merchants = new LinkedHashMap<>();
            questions.forEach(question -> merchants.putIfAbsent(
                question.transaction().merchantNorm(), question.transaction().merchantRaw()));
            return new MemoryRulesRequest.QuestionKind(first.code(), first.factType(), first.questionText(), first.options(),
                merchants.entrySet().stream().map(e -> new MemoryRulesRequest.Merchant(e.getKey(), e.getValue())).toList());
        }).toList();
    }

    /**
     * 규칙을 그룹으로 펼친다. 가맹점을 집은 규칙이 넓은 규칙보다 먼저이고, 같은 단계의 규칙끼리 답이 갈리는 그룹은 뺀다.
     * 모델 출력이라 기억, 질문 코드, 선택지, 가맹점이 실제로 있는지 다시 본다.
     */
    static List<MemorySuggestion> expand(
        List<MemoryRulesReply.Rule> rules, List<UserMemory> memories, List<QuestionGroup> groups
    ) {
        Map<UUID, UserMemory> memoryById = memories.stream()
            .collect(Collectors.toMap(UserMemory::id, Function.identity()));
        List<MemoryRulesReply.Rule> valid = rules.stream()
            .filter(rule -> rule != null && memoryById.containsKey(rule.memoryId()) && rule.code() != null)
            .filter(rule -> groups.stream().anyMatch(group -> matches(rule, group)))
            .toList();

        Map<MemoryRulesReply.Rule, List<QuestionGroup>> chosen = new LinkedHashMap<>();
        valid.forEach(rule -> chosen.put(rule, new ArrayList<>()));
        for (QuestionGroup group : groups) {
            List<MemoryRulesReply.Rule> candidates = valid.stream().filter(rule -> matches(rule, group)).toList();
            List<MemoryRulesReply.Rule> specific = candidates.stream().filter(rule -> rule.merchants() != null).toList();
            List<MemoryRulesReply.Rule> tier = specific.isEmpty() ? candidates : specific;
            Set<String> values = tier.stream().map(MemoryRulesReply.Rule::value).collect(Collectors.toSet());
            if (values.size() == 1) {
                chosen.get(tier.getFirst()).add(group);
            }
        }
        return chosen.entrySet().stream()
            .filter(entry -> !entry.getValue().isEmpty())
            .map(entry -> MemorySuggestion.of(memoryById.get(entry.getKey().memoryId()), entry.getKey().value(),
                entry.getKey().merchants() == null, entry.getValue()))
            .toList();
    }

    private static boolean matches(MemoryRulesReply.Rule rule, QuestionGroup group) {
        Question first = group.questions().getFirst();
        return rule.code().equals(first.code())
            && first.options().contains(rule.value())
            && (rule.merchants() == null || rule.merchants().contains(first.transaction().merchantNorm()));
    }
}
