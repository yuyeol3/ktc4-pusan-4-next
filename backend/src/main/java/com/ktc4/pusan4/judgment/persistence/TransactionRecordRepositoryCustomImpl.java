package com.ktc4.pusan4.judgment.persistence;

import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ktc4.pusan4.judgment.persistence.TransactionConditions.judgmentTarget;

class TransactionRecordRepositoryCustomImpl implements TransactionRecordRepositoryCustom {

    private static final QTransactionRecordEntity TRANSACTION = new QTransactionRecordEntity("transaction");
    private static final QJudgmentEntity JUDGMENT = new QJudgmentEntity("judgment");

    private final JPAQueryFactory queryFactory;
    private final EntityManager entityManager;

    TransactionRecordRepositoryCustomImpl(JPAQueryFactory queryFactory, EntityManager entityManager) {
        this.queryFactory = queryFactory;
        this.entityManager = entityManager;
    }

    @Override
    public void pointCurrentJudgmentsUnlessOverridden(Map<UUID, UUID> judgmentIdByTransactionId) {
        if (judgmentIdByTransactionId.isEmpty()) {
            return;
        }
        // 새 판정 행이 들어간 뒤에 가리킨다(current_judgment_id FK)
        entityManager.flush();
        String rows = String.join(", ", Collections.nCopies(judgmentIdByTransactionId.size(), "(cast(? as uuid), cast(? as uuid))"));
        Query update = entityManager.createNativeQuery("""
            update transaction t set current_judgment_id = v.judgment_id
            from (values %s) as v(transaction_id, judgment_id)
            where t.id = v.transaction_id
              and not exists (select 1 from judgment_override o where o.transaction_id = t.id and o.active)
            """.formatted(rows));
        int position = 1;
        for (Map.Entry<UUID, UUID> entry : judgmentIdByTransactionId.entrySet()) {
            update.setParameter(position++, entry.getKey());
            update.setParameter(position++, entry.getValue());
        }
        update.executeUpdate();
    }

    @Override
    public List<UUID> findRunTargetIds(UUID batchId) {
        return queryFactory.select(TRANSACTION.id)
            .from(TRANSACTION)
            .where(TRANSACTION.batchId.eq(batchId), judgmentTarget(TRANSACTION))
            .orderBy(TRANSACTION.approvedAt.asc(), TRANSACTION.id.asc())
            .fetch();
    }

    @Override
    public List<UUID> findJudgedTargetIdsByMerchant(UUID batchId, String merchantNorm) {
        return queryFactory.select(TRANSACTION.id)
            .from(TRANSACTION)
            .where(
                TRANSACTION.batchId.eq(batchId),
                TRANSACTION.merchantNorm.eq(merchantNorm),
                judgmentTarget(TRANSACTION),
                JPAExpressions.selectOne().from(JUDGMENT).where(JUDGMENT.transactionId.eq(TRANSACTION.id)).exists()
            )
            .fetch();
    }
}
