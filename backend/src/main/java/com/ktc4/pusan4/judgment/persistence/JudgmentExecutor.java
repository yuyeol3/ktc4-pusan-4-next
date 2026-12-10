package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.holiday.HolidayCalendar;
import com.ktc4.pusan4.judgment.domain.AmountCalculator;
import com.ktc4.pusan4.judgment.domain.Judgment;
import com.ktc4.pusan4.judgment.domain.JudgmentEngine;
import com.ktc4.pusan4.judgment.domain.JudgmentOrigin;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.domain.TransactionInput;
import com.ktc4.pusan4.judgment.domain.UserContext;
import com.ktc4.pusan4.judgment.domain.UserFactIndex;
import com.ktc4.pusan4.user.domain.BusinessContext;
import com.ktc4.pusan4.user.persistence.BusinessContextService;
import jakarta.persistence.NoResultException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 거래 한 건을 판정해 새 revision 으로 저장한다 (api.md 0.2).
 * 엔진 judge() 는 순수 함수로 두고, 입력(거래, Context, batch UserFact, 공휴일)을 모으고 결과를 저장하는 일을 여기서 한다.
 * 어떤 거래를 판정할지(판정 대상·분류 완료 여부)는 호출하는 쪽이 정한다.
 */
@Service
public class JudgmentExecutor {

    private static final int REJUDGE_CHUNK = 1_000;

    private final RuleSet ruleSet;
    private final String rulesCommitSha;
    private final HolidayCalendar holidayCalendar;
    private final TransactionRecordRepository transactionRepository;
    private final UserFactPersistenceService userFactService;
    private final JudgmentService judgmentService;
    private final QuestionQueueRepository questionRepository;
    private final BusinessContextService contextService;
    private final LimitSettlementService limitSettlement;

    public JudgmentExecutor(
        RuleSet ruleSet,
        @Value("${app.rules.commit-sha}") String rulesCommitSha,
        HolidayCalendar holidayCalendar,
        TransactionRecordRepository transactionRepository,
        UserFactPersistenceService userFactService,
        JudgmentService judgmentService,
        QuestionQueueRepository questionRepository,
        BusinessContextService contextService,
        LimitSettlementService limitSettlement
    ) {
        this.ruleSet = ruleSet;
        this.rulesCommitSha = rulesCommitSha;
        this.holidayCalendar = holidayCalendar;
        this.transactionRepository = transactionRepository;
        this.userFactService = userFactService;
        this.judgmentService = judgmentService;
        this.questionRepository = questionRepository;
        this.contextService = contextService;
        this.limitSettlement = limitSettlement;
    }

    /**
     * @param context 판정에 쓸 문진 버전. 버전은 revision 에 남는다(user_context_version).
     * @param origin  이 revision 을 만든 직접 원인 (api.md 4)
     */
    @Transactional
    public UUID judge(UUID transactionId, BusinessContext context, JudgmentOrigin origin) {
        return judge(transactionId, context, origin, references());
    }

    /** 여러 건을 판정하는 쪽(run, rejudge)이 references 를 한 번 만들어 건마다 넘긴다. */
    @Transactional
    UUID judge(UUID transactionId, BusinessContext context, JudgmentOrigin origin, JudgmentReferences references) {
        TransactionRecordEntity transaction = transactionRepository.findById(transactionId)
            .orElseThrow(NoResultException::new);
        UUID judgmentId = judgmentService.save(command(transaction, context, origin, references), references.statuteVersions());
        questionRepository.cancelPendingOfOtherRevisions(transactionId, judgmentId);
        return judgmentId;
    }

    /**
     * run 이 한 묶음을 판정한다. 건마다 judge 를 부른 것과 같은 판정을 저장하되, 거래 조회와 잠금, 저장 쿼리를 묶음에 한 번씩 보낸다.
     * 건마다 부르면 판정 하나에 DB 왕복이 일곱 번 생겨, 1만 건이면 계산(약 0.05초)보다 왕복이 수백 배 오래 걸렸다.
     */
    @Transactional
    void judgeAll(List<UUID> transactionIds, BusinessContext context, JudgmentOrigin origin, JudgmentReferences references) {
        List<TransactionRecordEntity> transactions = transactionRepository.findAllByIdForUpdate(transactionIds);
        if (transactions.size() != transactionIds.size()) {
            throw new NoResultException("Some transactions do not exist");
        }
        judgmentService.saveAll(
            transactions.stream().map(transaction -> command(transaction, context, origin, references)).toList(),
            references.statuteVersions()
        );
    }

    private SaveJudgmentCommand command(
        TransactionRecordEntity transaction, BusinessContext context, JudgmentOrigin origin, JudgmentReferences references
    ) {
        if (!transaction.userId().equals(context.userId())) {
            throw new IllegalArgumentException("Context belongs to another user: " + context.id());
        }
        BatchUserFacts batchFacts = references.userFacts();
        UserFactIndex facts = batchFacts.index(transaction.userId(), transaction.batchId());
        TransactionInput input = transaction.toInput();
        UserContext userContext = new UserContext(context.industryCode(), context.hasEmployee(), context.homeOfficeRatio());
        Judgment judgment = JudgmentEngine.judge(input, userContext, facts, ruleSet, references.publicHolidays());

        LocalDate approvedAt = transaction.approvedAt();
        return new SaveJudgmentCommand(
            transaction.id(), origin, rulesCommitSha, context.version(),
            approvedAt.getYear(), approvedAt,
            transaction.merchantCategory(), transaction.merchantRaw(), context.industryCode(),
            batchFacts.idsOf(transaction.userId(), transaction.batchId(), judgment.usedFacts()),
            judgment, AmountCalculator.finalAmount(judgment, input, userContext)
        );
    }

    JudgmentReferences references() {
        return new JudgmentReferences(
            holidayCalendar.publicHolidays(),
            judgmentService.statuteVersions(ruleSet.statuteIds()),
            new BatchUserFacts(userFactService)
        );
    }

    /**
     * 여러 거래를 같은 문진 버전으로 다시 판정한다. 질문 응답(단건·일괄)과 분류 응답이 부르고, origin 은 거래마다 다를 수 있다.
     * 넘긴 Map 의 순서대로 판정한다.
     * Context 버전은 호출하는 쪽이 api.md 규칙(질문 응답은 질문이 생긴 판정의 버전, 분류 응답은 완료 run 의 버전)으로 정해 넘긴다.
     * 호출한 쪽 트랜잭션에 묶여, 한 건이라도 실패하면 응답 전체가 롤백된다.
     * 판정 입력은 여기서 읽으므로, 호출한 쪽이 먼저 저장한 UserFact(질문 응답)가 반영된다.
     * 끝나면 한도를 다시 집계한다(같은 트랜잭션, 접대비와 닿지 않으면 건너뜀). 집계는 사용자 락을 잡으므로, 호출한 쪽이 거래 락보다
     * 사용자 락을 먼저 잡아 두어야 한다(UserFactPersistenceService.nextVersion 의 락 순서).
     */
    @Transactional
    public void rejudge(UUID userId, Map<UUID, JudgmentOrigin> origins, int contextVersion) {
        if (origins.isEmpty()) {
            return;
        }
        BusinessContext context = contextService.version(userId, contextVersion);
        JudgmentReferences references = references();
        if (origins.size() == 1) {
            Map.Entry<UUID, JudgmentOrigin> only = origins.entrySet().iterator().next();
            judge(only.getKey(), context, only.getValue(), references);
        } else {
            rejudgeAll(origins, context, references);
        }
        limitSettlement.settleAfterRejudge(userId, origins.keySet());
    }

    /**
     * 여러 거래 재판정. 건마다 judge 를 부르면 쿼리마다 Hibernate 가 영속성 컨텍스트를 flush 해
     * 거래 수의 제곱으로 느려진다(800건에 수 분). run 묶음 판정과 같이 saveAll 로 묶어 보낸다.
     */
    private void rejudgeAll(Map<UUID, JudgmentOrigin> origins, BusinessContext context, JudgmentReferences references) {
        List<UUID> allIds = List.copyOf(origins.keySet());
        for (int from = 0; from < allIds.size(); from += REJUDGE_CHUNK) {
            List<UUID> chunk = allIds.subList(from, Math.min(from + REJUDGE_CHUNK, allIds.size()));
            List<TransactionRecordEntity> transactions = transactionRepository.findAllByIdForUpdate(chunk);
            if (transactions.size() != chunk.size()) {
                throw new NoResultException("Some transactions do not exist");
            }
            judgmentService.saveAll(
                transactions.stream()
                    .map(transaction -> command(transaction, context, origins.get(transaction.id()), references))
                    .toList(),
                references.statuteVersions()
            );
            questionRepository.flushAndClear();
        }
    }
}
