package com.ktc4.pusan4.assistant.api;

import com.ktc4.pusan4.memory.domain.MemoryUpdate;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/** AI 서버 응답에 백엔드가 반영한 기억 작업을 더한다 (agent-secretary.md 9장). */
public record ChatResponse(
    String answer,
    @Schema(description = "제안 카드. [적용]을 누르면 프론트가 kind 로 기존 API 를 고른다") List<Map<String, Object>> proposals,
    String traceId,
    @Schema(description = "이 턴에 반영한 기억 작업. 화면이 「기억했습니다」와 [지우기]를 보인다") List<MemoryUpdate> memoryUpdates,
    @Schema(description = "이 문답의 서명. 다음 턴 history 의 이 답에 sig 로 그대로 싣는다") String sig
) {
}
