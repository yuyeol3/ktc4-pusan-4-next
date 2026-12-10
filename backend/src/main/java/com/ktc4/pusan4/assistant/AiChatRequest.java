package com.ktc4.pusan4.assistant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ktc4.pusan4.assistant.api.ChatRequest;
import com.ktc4.pusan4.memory.domain.UserMemory;

import java.util.List;
import java.util.UUID;

/**
 * AI 서버로 보내는 대화 한 턴. 화면이 보낸 요청에 백엔드가 DB 에서 읽은 기억을 더한다.
 * 기억은 화면 요청(ChatRequest)에 두지 않는다. 두면 브라우저가 지어낸 기억을 지시문에 실을 수 있다.
 * 빈 필드는 싣지 않는다(ChatRequest 와 같은 이유).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
record AiChatRequest(
    String message,
    List<Message> history,
    ChatRequest.Context context,
    String sessionId,
    List<Memory> memories
) {

    /** 서명(sig)은 백엔드만 본다. AI 서버와 추적에는 보내지 않는다 */
    record Message(String role, String content) {
    }

    /** 지시문에는 정리한 한 줄만 싣는다. 사용자의 말(quote)은 질문 채우기 근거로만 쓴다. */
    record Memory(UUID id, String fact) {
    }

    /** history 는 서명을 확인한 기록이다(HistorySignature). 맞지 않으면 null 을 받아 싣지 않는다 */
    static AiChatRequest of(ChatRequest request, List<ChatRequest.Message> history, List<UserMemory> memories) {
        return new AiChatRequest(request.message(),
            history == null ? null : history.stream().map(message -> new Message(message.role(), message.content())).toList(),
            request.context(), request.sessionId(),
            memories.isEmpty() ? null : memories.stream().map(memory -> new Memory(memory.id(), memory.fact())).toList());
    }
}
