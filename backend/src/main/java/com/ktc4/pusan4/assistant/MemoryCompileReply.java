package com.ktc4.pusan4.assistant;

import java.util.List;
import java.util.UUID;

/**
 * AI 서버 POST /memory/compile 응답. merchantKeywords 가 null 이면 그 질문 코드 전체에 쓰는 넓은 규칙이다.
 * billable 이 false 이면 무료 자체 서빙 모델(pickle-general)을 쓴 것이므로 유료 토큰 한도에 세지 않는다.
 */
record MemoryCompileReply(List<Rule> rules, Long tokens, Boolean billable) {

    record Rule(UUID memoryId, String code, String value, List<String> merchantKeywords) {
    }

    long billableTokens() {
        return Boolean.FALSE.equals(billable) || tokens == null ? 0 : tokens;
    }
}
