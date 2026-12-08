package com.ktc4.pusan4.assistant;

import java.util.List;
import java.util.UUID;

/**
 * AI 서버의 적용 규칙. merchants 가 null 이면 그 질문 종류의 모든 가맹점이다(넓은 근거).
 * AI 서버가 이미 검사했지만 백엔드가 펼치기 전에 다시 본다(MemorySuggestionService).
 */
record MemoryRulesReply(List<Rule> rules, Long tokens) {

    record Rule(UUID memoryId, String code, String value, List<String> merchants) {
    }

    long usedTokens() {
        return tokens == null ? 0 : tokens;
    }
}
