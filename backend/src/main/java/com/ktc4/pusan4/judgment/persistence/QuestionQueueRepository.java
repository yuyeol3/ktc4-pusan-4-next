package com.ktc4.pusan4.judgment.persistence;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 판정 대상 조건을 쓰는 질문 목록(findRows)은 {@link QuestionQueueRepositoryCustom} 에 있다. */
interface QuestionQueueRepository
    extends Repository<QuestionQueueEntity, UUID>, PersistenceContextSync, QuestionQueueRepositoryCustom {

    QuestionQueueEntity save(QuestionQueueEntity question);

    record QuestionRow(QuestionQueueEntity question, UUID transactionId, UUID batchId) {
    }

    @Query("""
        select new com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository$AnswerTarget(
            question, transaction.id, transaction.batchId, judgment.userContextVersion)
        from QuestionQueueEntity question, JudgmentEntity judgment, TransactionRecordEntity transaction
        where question.id in :questionIds
          and question.judgmentId = judgment.id
          and judgment.transactionId = transaction.id
          and transaction.userId = :userId
        """)
    List<AnswerTarget> findAnswerTargets(
        @Param("questionIds") Collection<UUID> questionIds,
        @Param("userId") UUID userId
    );

    // 같은 답을 공유하는 질문 (api.md 3.10). 취소된 질문은 빠진다.
    @Query("""
        select new com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository$AnswerTarget(
            question, transaction.id, transaction.batchId, judgment.userContextVersion)
        from QuestionQueueEntity question, JudgmentEntity judgment, TransactionRecordEntity transaction
        where question.judgmentId = judgment.id
          and judgment.transactionId = transaction.id
          and transaction.batchId = :batchId
          and question.groupKey = :groupKey
          and question.factType = :factType
          and question.status <> 'CANCELED'
        """)
    List<AnswerTarget> findSiblings(
        @Param("batchId") UUID batchId,
        @Param("groupKey") String groupKey,
        @Param("factType") String factType
    );

    // 같은 Batch 의 취소되지 않은 질문의 최소 정보만 읽는다. 일괄·묶음 응답이 엔티티 전체를 올리고 dirty check 하지 않게 한다.
    @Query("""
        select new com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository$SiblingRef(
            question.id, question.groupKey, question.factType, question.status, transaction.id, judgment.userContextVersion)
        from QuestionQueueEntity question, JudgmentEntity judgment, TransactionRecordEntity transaction
        where question.judgmentId = judgment.id
          and judgment.transactionId = transaction.id
          and transaction.batchId = :batchId
          and question.status <> 'CANCELED'
        """)
    List<SiblingRef> findNonCanceledRefsInBatch(@Param("batchId") UUID batchId);

    /** 일괄·묶음 응답과 묶음 답 취소에서 형제 질문과 재판정 대상을 묶는 데 쓰는 최소 투영. */
    record SiblingRef(
        UUID questionId, String groupKey, String factType, String status, UUID transactionId, int contextVersion
    ) {
    }

    /** 답할 질문과, 그 질문이 생긴 판정의 거래·batch·Context 버전. */
    record AnswerTarget(QuestionQueueEntity question, UUID transactionId, UUID batchId, int contextVersion) {
    }

    // 지난번 답 (api.md 3.14): 같은 사용자의 다른 batch 에서 답한 질문과 그 질문이 가리키는 UserFact.
    // 사용자 조건은 거래의 user_id 로 건다. 다른 사용자의 답이 섞이면 안 되는 자리다(agent-secretary.md QR-12).
    @Query("""
        select new com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository$PastAnswerRow(
            question.reasonCode, question.groupKey, transaction.merchantNorm, fact,
            batch.id, batch.periodStart, batch.periodEnd, batch.cardIssuer)
        from QuestionQueueEntity question, JudgmentEntity judgment, TransactionRecordEntity transaction,
             UserFactEntity fact, UploadBatchEntity batch
        where question.judgmentId = judgment.id
          and judgment.transactionId = transaction.id
          and transaction.userId = :userId
          and transaction.batchId <> :batchId
          and batch.id = transaction.batchId
          and question.status = 'ANSWERED'
          and fact.id = question.answeredFactId
          and question.reasonCode in :codes
        """)
    List<PastAnswerRow> findPastAnswers(
        @Param("userId") UUID userId,
        @Param("batchId") UUID batchId,
        @Param("codes") Collection<String> codes
    );

    record PastAnswerRow(String code, String groupKey, String merchantNorm, UserFactEntity fact, UUID batchId,
        LocalDate periodStart, LocalDate periodEnd, String cardIssuer) {
    }

    @Query("""
        select question
        from QuestionQueueEntity question,
             JudgmentEntity judgment,
             TransactionRecordEntity transaction,
             UploadBatchEntity batch
        where question.id = :questionId
          and question.judgmentId = judgment.id
          and judgment.transactionId = transaction.id
          and transaction.batchId = batch.id
          and batch.userId = :userId
        """)
    Optional<QuestionQueueEntity> findForUser(
        @Param("questionId") UUID questionId,
        @Param("userId") UUID userId
    );

    @Query("""
        select transaction.batchId
        from QuestionQueueEntity question,
             JudgmentEntity judgment,
             TransactionRecordEntity transaction
        where question.id = :questionId
          and question.judgmentId = judgment.id
          and judgment.transactionId = transaction.id
        """)
    UUID findBatchId(@Param("questionId") UUID questionId);

    // 새 revision 이 생기면 같은 거래의 이전 revision 에 남은 대기 질문은 더 필요 없다 (api.md 3.12).
    // 아직 필요한 질문은 새 revision 이 다시 만든다. 답한 질문(ANSWERED)은 이력이라 그대로 둔다.
    @Modifying
    @Query("""
        update QuestionQueueEntity question
        set question.status = 'CANCELED'
        where question.status = 'PENDING'
          and question.judgmentId in (
            select judgment.id
            from JudgmentEntity judgment
            where judgment.transactionId = :transactionId
              and judgment.id <> :judgmentId
          )
        """)
    int cancelPendingOfOtherRevisions(
        @Param("transactionId") UUID transactionId,
        @Param("judgmentId") UUID judgmentId
    );

    // 위와 같은 일을 여러 거래에 한 문장으로 한다(run 묶음 판정). judgmentIds 는 이번에 만든 revision 이다.
    @Modifying
    @Query("""
        update QuestionQueueEntity question
        set question.status = 'CANCELED'
        where question.status = 'PENDING'
          and question.judgmentId in (
            select judgment.id
            from JudgmentEntity judgment
            where judgment.transactionId in :transactionIds
              and judgment.id not in :judgmentIds
          )
        """)
    int cancelPendingOfOtherRevisions(
        @Param("transactionIds") Collection<UUID> transactionIds,
        @Param("judgmentIds") Collection<UUID> judgmentIds
    );
}
