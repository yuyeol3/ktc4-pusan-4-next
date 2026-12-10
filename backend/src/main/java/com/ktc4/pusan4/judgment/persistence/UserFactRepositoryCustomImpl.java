package com.ktc4.pusan4.judgment.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

class UserFactRepositoryCustomImpl implements UserFactRepositoryCustom {

    private static final int BATCH_SIZE = 500;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    UserFactRepositoryCustomImpl(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void insertAll(List<UserFactRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Map<Map<String, Object>, String> jsonCache = new HashMap<>();
        jdbcTemplate.batchUpdate("""
            insert into user_fact
                (id, user_id, batch_id, scope_key, fact_type, value, version, source, withdrawn, evidence)
            values (?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?)
            """, rows, BATCH_SIZE, (ps, row) -> {
            String valueJson = jsonCache.computeIfAbsent(row.value(), this::toJson);
            ps.setObject(1, row.id());
            ps.setObject(2, row.userId());
            ps.setObject(3, row.batchId());
            ps.setString(4, row.scopeKey());
            ps.setString(5, row.factType());
            ps.setString(6, valueJson);
            ps.setInt(7, row.version());
            ps.setString(8, row.source().name());
            ps.setBoolean(9, row.withdrawn());
            ps.setString(10, row.evidence());
        });
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize user_fact value", e);
        }
    }
}
