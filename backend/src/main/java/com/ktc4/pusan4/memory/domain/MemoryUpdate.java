package com.ktc4.pusan4.memory.domain;

import java.util.UUID;

/** 실제로 반영한 기억 작업. 화면이 "기억했습니다"와 [지우기]를 보인다. DELETE 의 fact 는 지운 사실이다. */
public record MemoryUpdate(MemoryOperation.Op op, UUID id, String fact) {
}
