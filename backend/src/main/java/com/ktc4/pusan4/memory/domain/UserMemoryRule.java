package com.ktc4.pusan4.memory.domain;

import java.util.List;
import java.util.UUID;

/**
 * 기억에서 컴파일해 DB 에 저장해 둔 질문 적용 규칙 (docs/agent-secretary.md 3.2).
 * merchantKeywords 가 null 이면 그 질문 코드 전체에 쓰는 넓은 규칙이다.
 */
public record UserMemoryRule(UUID memoryId, String code, String value, List<String> merchantKeywords) {

    public UserMemoryRule {
        merchantKeywords = merchantKeywords == null ? null : List.copyOf(merchantKeywords);
    }

    public boolean broad() {
        return merchantKeywords == null;
    }
}
