package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.limit.LimitAllocation;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

class LimitBucketEntryRepositoryCustomImpl implements LimitBucketEntryRepositoryCustom {

    private static final int CHUNK_SIZE = 1_000;

    private final EntityManager entityManager;

    LimitBucketEntryRepositoryCustomImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public void insertProvisional(UUID userId, int taxYear, String bucketCode, List<LimitAllocation> allocations) {
        if (allocations.isEmpty()) {
            return;
        }
        // 새 판정 행이 들어간 뒤에 FK(judgment_id) 를 가리킨다.
        entityManager.flush();
        for (int from = 0; from < allocations.size(); from += CHUNK_SIZE) {
            List<LimitAllocation> chunk = allocations.subList(from, Math.min(from + CHUNK_SIZE, allocations.size()));
            String rows = String.join(", ", Collections.nCopies(
                chunk.size(), "(cast(? as uuid), cast(? as bigint), cast(? as bigint))"
            ));
            Query insert = entityManager.createNativeQuery("""
                insert into limit_bucket_entry
                    (user_id, tax_year, bucket_code, judgment_id, tagged_amount, allowed_amount, state)
                select cast(? as uuid), cast(? as integer), cast(? as varchar),
                       v.judgment_id, v.tagged_amount, v.allowed_amount, '잠정'
                from (values %s) as v(judgment_id, tagged_amount, allowed_amount)
                """.formatted(rows));
            insert.setParameter(1, userId);
            insert.setParameter(2, taxYear);
            insert.setParameter(3, bucketCode);
            int position = 4;
            for (LimitAllocation allocation : chunk) {
                insert.setParameter(position++, allocation.judgmentId());
                insert.setParameter(position++, allocation.taggedAmount());
                insert.setParameter(position++, allocation.allowedAmount());
            }
            insert.executeUpdate();
        }
    }
}
