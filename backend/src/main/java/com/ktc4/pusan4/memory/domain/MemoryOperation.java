package com.ktc4.pusan4.memory.domain;

import java.util.UUID;

/**
 * AI 서버가 대화 한 턴에서 낸 기억 작업. 실행은 백엔드가 검사한 뒤에 한다.
 * ADD 는 id 가 없고, UPDATE 와 DELETE 는 고칠 기억의 id 가 있다. 셋 다 quote 가 이번 턴 사용자 메시지에 있어야 한다.
 */
public record MemoryOperation(Op op, UUID id, String fact, String quote) {

    public enum Op { ADD, UPDATE, DELETE }
}
