package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.domain.AnswerSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

interface UserFactRepositoryCustom {

    void insertAll(List<UserFactRow> rows);

    record UserFactRow(
        UUID id,
        UUID userId,
        UUID batchId,
        String scopeKey,
        String factType,
        Map<String, Object> value,
        int version,
        AnswerSource source,
        boolean withdrawn,
        String evidence
    ) {
    }
}
