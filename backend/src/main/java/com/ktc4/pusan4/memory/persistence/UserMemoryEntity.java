package com.ktc4.pusan4.memory.persistence;

import com.ktc4.pusan4.memory.domain.UserMemory;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "user_memory")
class UserMemoryEntity {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(nullable = false)
    private String fact;

    @Column(nullable = false)
    private String quote;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Column(name = "rules_compiled_at")
    private OffsetDateTime rulesCompiledAt;

    protected UserMemoryEntity() {
    }

    UserMemoryEntity(UUID id, UUID userId, String fact, String quote, OffsetDateTime now) {
        this.id = id;
        this.userId = userId;
        this.fact = fact;
        this.quote = quote;
        this.createdAt = now;
        this.updatedAt = now;
    }

    void rewrite(String fact, String quote, OffsetDateTime now) {
        this.fact = fact;
        this.quote = quote;
        this.updatedAt = now;
        this.rulesCompiledAt = null;
    }

    void markCompiled(OffsetDateTime now) {
        this.rulesCompiledAt = now;
    }

    UUID id() {
        return id;
    }

    String fact() {
        return fact;
    }

    OffsetDateTime updatedAt() {
        return updatedAt;
    }

    UserMemory toDomain() {
        return new UserMemory(id, fact, quote, createdAt, updatedAt);
    }
}
