package com.ktc4.pusan4.judgment.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktc4.pusan4.judgment.domain.QuestionStatus;
import com.ktc4.pusan4.judgment.domain.Verdict;
import com.ktc4.pusan4.judgment.persistence.JudgmentRepository.LimitTagged;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.Predicate;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.jpa.JPAExpressions;
import com.querydsl.jpa.impl.JPAQuery;
import com.querydsl.jpa.impl.JPAQueryFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.ktc4.pusan4.judgment.persistence.TransactionConditions.judgmentTarget;

class JudgmentRepositoryCustomImpl implements JudgmentRepositoryCustom {

    private static final int BATCH_SIZE = 500;

    private static final QJudgmentEntity JUDGMENT = new QJudgmentEntity("judgment");
    private static final QTransactionRecordEntity TRANSACTION = new QTransactionRecordEntity("transaction");
    private static final QQuestionQueueEntity PENDING_QUESTION = new QQuestionQueueEntity("pendingQuestion");
    private static final QJudgmentEntity ASKED_JUDGMENT = new QJudgmentEntity("askedJudgment");

    private final JPAQueryFactory queryFactory;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JudgmentRepositoryCustomImpl(JPAQueryFactory queryFactory, JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.queryFactory = queryFactory;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public Page<JudgmentEntity> findPage(UUID userId, JudgmentListQuery query, Pageable pageable) {
        Predicate[] conditions = conditions(userId, query);
        JPAQuery<JudgmentEntity> rows = queryFactory.selectFrom(JUDGMENT)
            .from(TRANSACTION)
            .where(conditions)
            .orderBy(query.sort() == JudgmentListQuery.Sort.APPROVED_AT
                ? new OrderSpecifier<?>[] {TRANSACTION.approvedAt.desc(), JUDGMENT.id.desc()}
                : new OrderSpecifier<?>[] {JUDGMENT.computedAt.desc(), JUDGMENT.id.desc()});
        if (pageable.isPaged()) {
            rows.offset(pageable.getOffset()).limit(pageable.getPageSize());
        }
        return PageableExecutionUtils.getPage(rows.fetch(), pageable,
            () -> queryFactory.select(JUDGMENT.count()).from(JUDGMENT, TRANSACTION).where(conditions).fetchOne());
    }

    @Override
    public List<SummaryRow> findSummaryRows(UUID userId, JudgmentListQuery query) {
        return queryFactory
            .select(Projections.constructor(SummaryRow.class,
                JUDGMENT.id, JUDGMENT.verdict, JUDGMENT.account, JUDGMENT.finalAmount, TRANSACTION.amount,
                new CaseBuilder().when(awaitingAnswer()).then(true).otherwise(false),
                TRANSACTION.approvedAt.year(),
                new CaseBuilder().when(JUDGMENT.judgmentOverrideId.isNotNull()).then(true).otherwise(false)))
            .from(JUDGMENT, TRANSACTION)
            .where(conditions(userId, query))
            .fetch();
    }

    private static Predicate[] conditions(UUID userId, JudgmentListQuery query) {
        LocalDate yearStart = query.year() == null ? null : LocalDate.of(query.year(), 1, 1);
        return new Predicate[] {
            TRANSACTION.id.eq(JUDGMENT.transactionId),
            TRANSACTION.userId.eq(userId),
            query.transactionId() == null ? null : TRANSACTION.id.eq(query.transactionId()),
            query.batchId() == null ? null : TRANSACTION.batchId.eq(query.batchId()),
            yearStart == null ? null
                : TRANSACTION.approvedAt.goe(yearStart).and(TRANSACTION.approvedAt.lt(yearStart.plusYears(1))),
            query.verdict() == null ? null : JUDGMENT.verdict.eq(query.verdict().name()),
            scope(query.transactionId(), query.runId(), !query.latestOnly()),
            query.awaiting() == null ? null : query.awaiting() ? awaitingAnswer() : awaitingAnswer().not(),
        };
    }

    /**
     * 답변 대기: 불가인데 그 거래에 답하지 않은 질문이 남았다. 질문은 revision 마다 생기므로 거래의 모든 판정에서 찾는다.
     * 질문 목록(api.md 3.9)이 판정 대상인 거래의 질문만 보이므로 여기도 판정 대상인 거래만 센다.
     */
    private static BooleanExpression awaitingAnswer() {
        return JUDGMENT.verdict.eq(Verdict.UNAVAILABLE.name())
            .and(judgmentTarget(TRANSACTION))
            .and(JPAExpressions.selectOne()
                .from(PENDING_QUESTION, ASKED_JUDGMENT)
                .where(PENDING_QUESTION.judgmentId.eq(ASKED_JUDGMENT.id),
                    ASKED_JUDGMENT.transactionId.eq(TRANSACTION.id),
                    PENDING_QUESTION.status.eq(QuestionStatus.PENDING.name()))
                .exists());
    }

    /** 범위 셋 중 하나. history 는 거르지 않는다. */
    private static BooleanExpression scope(UUID transactionId, UUID runId, boolean history) {
        if (runId != null) {
            return JUDGMENT.runId.eq(runId);
        }
        if (history) {
            return null;
        }
        BooleanExpression current = JUDGMENT.id.eq(TRANSACTION.currentJudgmentId);
        return transactionId != null ? current : current.and(judgmentTarget(TRANSACTION));
    }

    @Override
    public List<LimitTagged> findCurrentLimitTagged(UUID userId, String bucket) {
        return queryFactory
            .select(Projections.constructor(LimitTagged.class,
                JUDGMENT.id, TRANSACTION.approvedAt, JUDGMENT.finalAmount, TRANSACTION.amount))
            .from(TRANSACTION, JUDGMENT)
            .where(
                JUDGMENT.id.eq(TRANSACTION.currentJudgmentId),
                TRANSACTION.userId.eq(userId),
                judgmentTarget(TRANSACTION),
                JUDGMENT.verdict.eq("AVAILABLE"),
                Expressions.stringTemplate("function('jsonb_extract_path_text', {0}, 'limit_bucket')", JUDGMENT.attributes)
                    .eq(bucket)
            )
            .fetch();
    }

    @Override
    public void insertAll(List<JudgmentRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Map<Map<String, Object>, String> attributesCache = new HashMap<>();
        Map<List<String>, String> rulesCache = new HashMap<>();
        jdbcTemplate.batchUpdate("""
            insert into judgment (
                id, transaction_id, revision, rule_card_id, rule_card_version, rules_commit_sha,
                user_context_version, tax_year, verdict, blocked_at_gate, is_inference, unmatched_reason,
                is_out_of_scope, account, attributes, applied_rule_ids, final_amount,
                run_id, trigger_user_fact_id, classification_review_id, judgment_override_id
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?, ?, ?, ?, ?)
            """, rows, BATCH_SIZE, (ps, row) -> {
            String attributesJson = attributesCache.computeIfAbsent(row.attributes(), this::toJson);
            String rulesJson = rulesCache.computeIfAbsent(row.appliedRuleIds(), this::toJson);
            ps.setObject(1, row.id());
            ps.setObject(2, row.transactionId());
            ps.setInt(3, row.revision());
            ps.setString(4, row.ruleCardId());
            ps.setObject(5, row.ruleCardVersion(), Types.INTEGER);
            ps.setString(6, row.rulesCommitSha());
            ps.setInt(7, row.userContextVersion());
            ps.setInt(8, row.taxYear());
            ps.setString(9, row.verdict());
            ps.setString(10, row.blockedAtGate());
            ps.setBoolean(11, row.inference());
            ps.setString(12, row.unmatchedReason());
            ps.setBoolean(13, row.outOfScope());
            ps.setString(14, row.account());
            ps.setString(15, attributesJson);
            ps.setString(16, rulesJson);
            ps.setObject(17, row.finalAmount(), Types.BIGINT);
            setUuid(ps, 18, row.runId());
            setUuid(ps, 19, row.triggerUserFactId());
            setUuid(ps, 20, row.classificationReviewId());
            setUuid(ps, 21, row.judgmentOverrideId());
        });
    }

    @Override
    public void insertInputFacts(List<InputFactRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbcTemplate.batchUpdate(
            "insert into judgment_input_fact (judgment_id, user_fact_id) values (?, ?)",
            rows, BATCH_SIZE, (ps, row) -> {
                ps.setObject(1, row.judgmentId());
                ps.setObject(2, row.userFactId());
            });
    }

    private static void setUuid(PreparedStatement ps, int index, UUID value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.OTHER);
        } else {
            ps.setObject(index, value);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize judgment json", e);
        }
    }
}
