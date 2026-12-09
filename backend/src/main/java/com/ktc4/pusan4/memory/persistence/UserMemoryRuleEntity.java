package com.ktc4.pusan4.memory.persistence;

import com.ktc4.pusan4.memory.domain.UserMemoryRule;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "user_memory_rule")
class UserMemoryRuleEntity {

    @Id
    private UUID id;

    @Column(name = "memory_id", nullable = false)
    private UUID memoryId;

    @Column(name = "question_code", nullable = false)
    private String questionCode;

    @Column(name = "answer_value", nullable = false)
    private String answerValue;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "merchant_keywords", columnDefinition = "jsonb")
    private List<String> merchantKeywords;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected UserMemoryRuleEntity() {
    }

    UserMemoryRuleEntity(
        UUID id, UUID memoryId, String questionCode, String answerValue, List<String> merchantKeywords,
        OffsetDateTime createdAt
    ) {
        this.id = id;
        this.memoryId = memoryId;
        this.questionCode = questionCode;
        this.answerValue = answerValue;
        this.merchantKeywords = merchantKeywords == null ? null : List.copyOf(merchantKeywords);
        this.createdAt = createdAt;
    }

    UserMemoryRule toDomain() {
        return new UserMemoryRule(memoryId, questionCode, answerValue, merchantKeywords);
    }
}
