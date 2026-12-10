package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.assistant.api.ChatRequest;
import com.ktc4.pusan4.assistant.api.ChatResponse;
import com.ktc4.pusan4.memory.domain.MemoryOperation;
import com.ktc4.pusan4.memory.domain.MemoryUpdate;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import com.ktc4.pusan4.transaction.persistence.TransactionService;
import com.ktc4.pusan4.transaction.persistence.UploadBatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 비서 대화 중계 (api.md 3.14). 인증은 앞단 인터셉터가 했다. 여기서는 맥락의 업로드·거래가 요청한 사용자의 것인지 보고,
 * 사용자별 한도(턴 수, 하루 토큰)를 센 뒤 AI 서버로 넘긴다. 대화 기록은 저장하지 않는다(C-12).
 * 기억은 백엔드가 DB 에서 읽어 싣고, AI 서버가 낸 기억 작업은 검사한 뒤 반영한다(agent-secretary.md 3.2).
 */
@Service
public class AssistantRelayService {

    private static final Logger log = LoggerFactory.getLogger(AssistantRelayService.class);

    private final UploadBatchService batchService;
    private final TransactionService transactionService;
    private final AssistantRateLimiter rateLimiter;
    private final AssistantTokenBudget tokenBudget;
    private final AssistantClient client;
    private final UserMemoryService memoryService;
    private final MemoryRuleCompiler ruleCompiler;
    private final HistorySignature signature;

    AssistantRelayService(
        UploadBatchService batchService,
        TransactionService transactionService,
        AssistantRateLimiter rateLimiter,
        AssistantTokenBudget tokenBudget,
        AssistantClient client,
        UserMemoryService memoryService,
        MemoryRuleCompiler ruleCompiler,
        HistorySignature signature
    ) {
        this.batchService = batchService;
        this.transactionService = transactionService;
        this.rateLimiter = rateLimiter;
        this.tokenBudget = tokenBudget;
        this.client = client;
        this.memoryService = memoryService;
        this.ruleCompiler = ruleCompiler;
        this.signature = signature;
    }

    public ChatResponse chat(UUID userId, String authorization, ChatRequest request) {
        // 남의 ID 를 프롬프트 맥락에 싣지 않는다. 남의 것은 없는 것과 같은 404 다. 한도는 세지 않는다.
        ChatRequest.Context context = request.context();
        if (context != null && context.batchId() != null) {
            batchService.get(userId, context.batchId());
        }
        if (context != null && context.transactionId() != null) {
            transactionService.get(userId, context.transactionId());
        }
        try (AssistantRateLimiter.Lease ignored = rateLimiter.acquire(userId)) {
            tokenBudget.check(userId);
            // 서명이 맞지 않는 기록은 통째로 빼고 이번 말만 보낸다. 지어낸 비서의 말이나 사용자가 하지 않은 말이 모델과 인용 검사에 닿지 않는다.
            // 거절하지 않는 것은 키가 바뀐(재기동) 뒤 열려 있던 대화도 이어지게 하려고다
            boolean signed = signature.verifies(userId, request.sessionId(), request.history());
            if (!signed) {
                log.warn("비서 대화 기록의 서명이 맞지 않아 기록 없이 보낸다 user={}", userId);
            }
            AssistantClient.Reply reply = client.chat(authorization,
                AiChatRequest.of(request, signed ? request.history() : null, memoryService.list(userId)));
            tokenBudget.record(userId, reply.usedTokens());
            // 기억 작업의 인용은 이번 턴 메시지와만 대조한다. 기억은 매 턴 지시문에 실려 근거를 더 좁게 둔다(agent-secretary.md 3.2).
            List<MemoryUpdate> updates = memoryService.apply(userId, request.message(), reply.memory());
            List<UUID> changedIds = updates.stream()
                .filter(update -> update.op() == MemoryOperation.Op.ADD || update.op() == MemoryOperation.Op.UPDATE)
                .map(MemoryUpdate::id)
                .distinct()
                .toList();
            if (!changedIds.isEmpty()) {
                ruleCompiler.compile(userId, memoryService.listByIds(userId, changedIds));
            }
            return new ChatResponse(reply.answer(), reply.proposals(), reply.traceId(), updates,
                signature.sign(userId, request.sessionId(), request.message(), reply.answer()));
        }
    }
}
