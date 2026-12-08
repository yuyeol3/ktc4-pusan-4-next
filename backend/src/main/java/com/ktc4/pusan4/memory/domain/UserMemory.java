package com.ktc4.pusan4.memory.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Really 가 기억하는 사실 하나 (docs/agent-secretary.md 3.2). fact 는 Really 가 정리한 한 줄, quote 는 사용자가 한 말 그대로다. */
public record UserMemory(UUID id, String fact, String quote, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
}
