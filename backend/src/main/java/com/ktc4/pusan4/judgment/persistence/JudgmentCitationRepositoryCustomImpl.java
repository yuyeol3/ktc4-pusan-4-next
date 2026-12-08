package com.ktc4.pusan4.judgment.persistence;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class JudgmentCitationRepositoryCustomImpl implements JudgmentCitationRepositoryCustom {

    private final EntityManager entityManager;

    JudgmentCitationRepositoryCustomImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public void insertAll(Map<UUID, List<Long>> statuteVersionIdsByJudgmentId) {
        int count = statuteVersionIdsByJudgmentId.values().stream().mapToInt(List::size).sum();
        if (count == 0) {
            return;
        }
        entityManager.flush();
        String rows = String.join(", ", Collections.nCopies(count, "(cast(? as uuid), cast(? as bigint))"));
        Query insert = entityManager.createNativeQuery(
            "insert into judgment_citation (judgment_id, statute_version_id) values " + rows);
        int position = 1;
        for (Map.Entry<UUID, List<Long>> entry : statuteVersionIdsByJudgmentId.entrySet()) {
            for (Long statuteVersionId : entry.getValue()) {
                insert.setParameter(position++, entry.getKey());
                insert.setParameter(position++, statuteVersionId);
            }
        }
        insert.executeUpdate();
    }
}
