package com.ktc4.pusan4.judgment.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktc4.pusan4.judgment.domain.QuestionStatus;
import com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository.QuestionRow;
import com.querydsl.core.types.Predicate;
import com.querydsl.core.types.Projections;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Array;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ktc4.pusan4.judgment.persistence.TransactionConditions.judgmentTarget;

class QuestionQueueRepositoryCustomImpl implements QuestionQueueRepositoryCustom {

    private static final QQuestionQueueEntity QUESTION = new QQuestionQueueEntity("question");
    private static final QJudgmentEntity JUDGMENT = new QJudgmentEntity("judgment");
    private static final QTransactionRecordEntity TRANSACTION = new QTransactionRecordEntity("transaction");
    private static final QTransactionRecordEntity PENDING_TRANSACTION = new QTransactionRecordEntity("pendingTransaction");

    private static final int UPDATE_CHUNK_SIZE = 1_000;
    private static final int INSERT_BATCH_SIZE = 500;
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private final JPAQueryFactory queryFactory;
    private final EntityManager entityManager;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    QuestionQueueRepositoryCustomImpl(
        JPAQueryFactory queryFactory,
        EntityManager entityManager,
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper
    ) {
        this.queryFactory = queryFactory;
        this.entityManager = entityManager;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<QuestionRow> findRows(UUID userId, UUID batchId, UUID transactionId) {
        return rows(conditions(userId, batchId, transactionId, null)).fetch();
    }

    @Override
    public List<QuestionRow> findPendingRows(UUID userId, UUID batchId) {
        return rows(conditions(userId, batchId, null, QuestionStatus.PENDING.name())).fetch();
    }

    @Override
    public Page<QuestionRow> findRowsPage(
        UUID userId, UUID batchId, UUID transactionId, String status, Pageable pageable
    ) {
        Predicate[] conditions = conditions(userId, batchId, transactionId, status);
        List<QuestionRow> page = rows(conditions).offset(pageable.getOffset()).limit(pageable.getPageSize()).fetch();
        return PageableExecutionUtils.getPage(page, pageable,
            () -> queryFactory.select(QUESTION.count()).from(QUESTION, JUDGMENT, TRANSACTION).where(conditions).fetchOne());
    }

    @Override
    public PendingCount countPending(UUID userId, UUID batchId, UUID transactionId) {
        Predicate[] pending = conditions(userId, batchId, transactionId, QuestionStatus.PENDING.name());
        Long count = queryFactory.select(QUESTION.count()).from(QUESTION, JUDGMENT, TRANSACTION).where(pending).fetchOne();
        Long amount = queryFactory.select(PENDING_TRANSACTION.amount.sumLong().coalesce(0L))
            .from(PENDING_TRANSACTION)
            .where(PENDING_TRANSACTION.id.in(
                JPAExpressions.select(TRANSACTION.id).from(QUESTION, JUDGMENT, TRANSACTION).where(pending)))
            .fetchOne();
        return new PendingCount(count == null ? 0 : count, amount);
    }

    @Override
    public List<MemberRow> findMembers(UUID userId, UUID batchId, UUID transactionId, String status) {
        return queryFactory
            .select(Projections.constructor(MemberRow.class, QUESTION.id, TRANSACTION.batchId, QUESTION.groupKey,
                QUESTION.factType, QUESTION.status, TRANSACTION.id, TRANSACTION.approvedAt, TRANSACTION.amount))
            .from(QUESTION, JUDGMENT, TRANSACTION)
            .where(conditions(userId, batchId, transactionId, status))
            .fetch();
    }

    @Override
    public List<QuestionRow> findRowsByIds(Collection<UUID> questionIds) {
        if (questionIds.isEmpty()) {
            return List.of();
        }
        return queryFactory
            .select(Projections.constructor(QuestionRow.class, QUESTION, TRANSACTION.id, TRANSACTION.batchId))
            .from(QUESTION, JUDGMENT, TRANSACTION)
            .where(QUESTION.id.in(questionIds),
                QUESTION.judgmentId.eq(JUDGMENT.id),
                JUDGMENT.transactionId.eq(TRANSACTION.id))
            .orderBy(QUESTION.createdAt.asc(), QUESTION.id.asc())
            .fetch();
    }

    @Override
    public List<UUID> findPendingTransactionIds(Collection<UUID> transactionIds) {
        if (transactionIds.isEmpty()) {
            return List.of();
        }
        return queryFactory.selectDistinct(JUDGMENT.transactionId)
            .from(QUESTION, JUDGMENT)
            .where(QUESTION.judgmentId.eq(JUDGMENT.id),
                JUDGMENT.transactionId.in(transactionIds),
                QUESTION.status.eq(QuestionStatus.PENDING.name()))
            .fetch();
    }

    @Override
    public void recordAnswers(Map<UUID, UUID> factIdByQuestionId, OffsetDateTime answeredAt) {
        if (factIdByQuestionId.isEmpty()) {
            return;
        }
        // 새 UserFact 행이 DB 에 들어간 뒤에 FK(answered_fact_id) 를 가리킨다.
        entityManager.flush();
        List<Map.Entry<UUID, UUID>> entries = List.copyOf(factIdByQuestionId.entrySet());
        for (int from = 0; from < entries.size(); from += UPDATE_CHUNK_SIZE) {
            List<Map.Entry<UUID, UUID>> chunk = entries.subList(from, Math.min(from + UPDATE_CHUNK_SIZE, entries.size()));
            String rows = String.join(", ", Collections.nCopies(chunk.size(), "(cast(? as uuid), cast(? as uuid))"));
            Query update = entityManager.createNativeQuery("""
                update question_queue q
                set answered_fact_id = v.fact_id,
                    answered_at = ?,
                    status = 'ANSWERED'
                from (values %s) as v(question_id, fact_id)
                where q.id = v.question_id
                  and q.status <> 'CANCELED'
                """.formatted(rows));
            update.setParameter(1, answeredAt);
            int position = 2;
            for (Map.Entry<UUID, UUID> entry : chunk) {
                update.setParameter(position++, entry.getKey());
                update.setParameter(position++, entry.getValue());
            }
            update.executeUpdate();
        }
    }

    @Override
    public void insertPendingAll(List<NewQuestionRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Map<List<String>, String> optionsCache = new HashMap<>();
        jdbcTemplate.batchUpdate("""
            insert into question_queue
                (id, judgment_id, reason_code, question_text, group_key, fact_type, options, status)
            values (?, ?, ?, ?, ?, ?, cast(? as jsonb), 'PENDING')
            """, rows, INSERT_BATCH_SIZE, (ps, row) -> {
            String optionsJson = optionsCache.computeIfAbsent(row.options(), this::toJson);
            ps.setObject(1, row.id());
            ps.setObject(2, row.judgmentId());
            ps.setString(3, row.reasonCode());
            ps.setString(4, row.questionText());
            ps.setString(5, row.groupKey());
            ps.setString(6, row.factType());
            ps.setString(7, optionsJson);
        });
    }

    @Override
    public List<AnswerTargetRef> findAnswerTargetRefs(Collection<UUID> questionIds, UUID userId) {
        if (questionIds.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> optionsCache = new HashMap<>();
        return jdbcTemplate.query("""
            select q.id, t.batch_id, q.group_key, q.fact_type, q.status, q.options::text
            from question_queue q
            join judgment j on j.id = q.judgment_id
            join transaction t on t.id = j.transaction_id
            where q.id = any(?)
              and t.user_id = ?
            """, ps -> {
            Array ids = ps.getConnection().createArrayOf("uuid", questionIds.toArray(UUID[]::new));
            ps.setArray(1, ids);
            ps.setObject(2, userId);
        }, (rs, rowNum) -> {
            String optionsJson = rs.getString(6);
            List<String> options = optionsCache.computeIfAbsent(optionsJson, this::parseOptions);
            return new AnswerTargetRef(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                options
            );
        });
    }

    @Override
    public void withdrawAnswers(Collection<UUID> questionIds) {
        if (questionIds.isEmpty()) {
            return;
        }
        entityManager.flush();
        jdbcTemplate.update("""
            update question_queue
            set answered_fact_id = null,
                answered_at = null,
                status = 'PENDING'
            where id = any(?)
              and status = 'ANSWERED'
            """, ps -> {
            Array ids = ps.getConnection().createArrayOf("uuid", questionIds.toArray(UUID[]::new));
            ps.setArray(1, ids);
        });
    }

    private String toJson(List<String> options) {
        try {
            return objectMapper.writeValueAsString(options);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize question options", e);
        }
    }

    private List<String> parseOptions(String json) {
        try {
            return objectMapper.readValue(json, STRING_LIST);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize question options", e);
        }
    }

    private JPAQuery<QuestionRow> rows(Predicate[] conditions) {
        return queryFactory
            .select(Projections.constructor(QuestionRow.class, QUESTION, TRANSACTION.id, TRANSACTION.batchId))
            .from(QUESTION, JUDGMENT, TRANSACTION)
            .where(conditions)
            .orderBy(QUESTION.createdAt.asc(), QUESTION.id.asc());
    }

    private static Predicate[] conditions(UUID userId, UUID batchId, UUID transactionId, String status) {
        return new Predicate[] {
            QUESTION.judgmentId.eq(JUDGMENT.id),
            JUDGMENT.transactionId.eq(TRANSACTION.id),
            TRANSACTION.userId.eq(userId),
            batchId == null ? null : TRANSACTION.batchId.eq(batchId),
            transactionId == null ? null : TRANSACTION.id.eq(transactionId),
            status == null ? null : QUESTION.status.eq(status),
            judgmentTarget(TRANSACTION),
        };
    }
}
