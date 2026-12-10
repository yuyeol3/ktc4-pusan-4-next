package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.domain.AnswerSource;
import com.ktc4.pusan4.judgment.domain.JudgmentOrigin;
import com.ktc4.pusan4.judgment.domain.JudgmentOriginType;
import com.ktc4.pusan4.judgment.domain.PendingTotal;
import com.ktc4.pusan4.judgment.domain.Question;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.judgment.domain.QuestionScope;
import com.ktc4.pusan4.judgment.domain.QuestionStatus;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.domain.UserFact;
import com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository.AnswerTarget;
import com.ktc4.pusan4.judgment.persistence.QuestionQueueRepository.SiblingRef;
import com.ktc4.pusan4.judgment.persistence.QuestionQueueRepositoryCustom.AnswerTargetRef;
import com.ktc4.pusan4.judgment.persistence.UserFactPersistenceService.FactKey;
import com.ktc4.pusan4.shared.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 확인 질문 응답과 부분 재판정 (api.md 3.10), 답 취소 (3.10 답 취소), 일괄 응답 (api.md 3.11).
 * 새 JudgmentRun 은 만들지 않는다.
 */
@Service
public class QuestionAnswerService {

    private static final String MERCHANT_SCOPE = "merchant:";

    private final QuestionQueueRepository questionRepository;
    private final TransactionRecordRepository transactionRepository;
    private final UploadBatchRepository batchRepository;
    private final UserFactPersistenceService userFactService;
    private final QuestionQueryService queryService;
    private final JudgmentExecutor executor;
    private final LimitSettlementService limitSettlement;
    private final RuleSet rules;
    private final Clock clock;

    public QuestionAnswerService(
        QuestionQueueRepository questionRepository,
        TransactionRecordRepository transactionRepository,
        UploadBatchRepository batchRepository,
        UserFactPersistenceService userFactService,
        QuestionQueryService queryService,
        JudgmentExecutor executor,
        LimitSettlementService limitSettlement,
        RuleSet rules,
        Clock clock
    ) {
        this.questionRepository = questionRepository;
        this.transactionRepository = transactionRepository;
        this.batchRepository = batchRepository;
        this.userFactService = userFactService;
        this.queryService = queryService;
        this.executor = executor;
        this.limitSettlement = limitSettlement;
        this.rules = rules;
        this.clock = clock;
    }

    /**
     * 1. 검증 → 2~3. 답 기록(record) → 4~8. 재판정(rejudge). 한 거래라도 재판정에 실패하면 전체가 롤백된다.
     */
    @Transactional
    public QuestionAnswerResult answer(UUID userId, List<UUID> questionIds, String value, AnswerSource source) {
        return answer(userId, questionIds, value, source, null);
    }

    /** evidence 는 source 가 MEMORY 일 때 근거로 쓴 사용자의 말이다. 호출하는 쪽이 사용자의 기억에서 읽어 넘긴다. */
    @Transactional
    public QuestionAnswerResult answer(
        UUID userId, List<UUID> questionIds, String value, AnswerSource source, String evidence
    ) {
        // 일괄 응답 출처는 시스템만 쓴다. 지난번 답 불러오기가 약한 근거로 다루는 값이라 사용자가 붙이지 못하게 한다.
        // 기억 근거는 근거 문장과 함께여야 하고, 다른 출처는 근거 문장을 붙이지 못한다.
        if (source == AnswerSource.BULK || (source == AnswerSource.MEMORY) != (evidence != null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "요청 값이 올바르지 않습니다.");
        }
        // 검증 전에 사용자 락을 잡는다. 락 없이 검증하면 그사이 답 취소가 이 질문을 취소해도 옛 id 로 답이 들어간다
        limitSettlement.lockUser(userId);
        List<AnswerTarget> requested = findRequested(userId, questionIds);
        validateAnswerable(requested, value);
        // 기억으로 채우기는 대기 질문만 채운다. 화면이 읽어 둔 제안이 낡아 사용자가 고른 답을 덮지 않게 한다
        if (source == AnswerSource.MEMORY
            && requested.stream().anyMatch(target -> !target.question().isPending())) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "이미 답한 질문은 기억으로 채우지 않습니다.");
        }
        AnswerTarget first = requested.getFirst();
        Answered answered = record(userId, first.batchId(), first.question().groupKey(),
            first.question().factType(), value, source, evidence);
        int rejudged = rejudge(userId, List.of(answered));
        return new QuestionAnswerResult(answered.questionCount(), answered.factId(), rejudged);
    }

    /**
     * 답 취소 (api.md 3.10 답 취소). 응답의 거울이다. 같은 Batch·groupKey·factType 의 답한 질문을 모두 PENDING 으로
     * 돌리고, 취소를 UserFact 새 version 으로 남긴 뒤 응답이 재판정하는 거래를 같은 식으로 다시 판정한다.
     * 재판정한 revision 은 답이 없어 같은 질문을 새로 만들고, 돌려 둔 이전 revision 의 질문은 재판정이 취소한다.
     * 답한 질문이 없으면 아무것도 바꾸지 않는다(멱등).
     */
    @Transactional
    public QuestionWithdrawResult withdraw(UUID userId, List<UUID> questionIds) {
        // 대상을 읽기 전에 사용자 락을 잡는다. 락 없이 읽으면 그사이 들어온 응답이 답한 질문을 바꿔 놓는다(bulkAnswer 와 같다).
        limitSettlement.lockUser(userId);
        List<AnswerTarget> requested = findRequested(userId, questionIds);
        validateOneGroup(requested);
        if (requested.stream().allMatch(target -> target.question().isCanceled())) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "취소된 질문은 답을 취소할 수 없습니다.");
        }
        AnswerTarget first = requested.getFirst();
        UUID batchId = first.batchId();
        String groupKey = first.question().groupKey();
        String factType = first.question().factType();

        List<AnswerTarget> siblings = questionRepository.findSiblings(batchId, groupKey, factType);
        if (siblings.stream().noneMatch(sibling -> sibling.question().isAnswered())) {
            return new QuestionWithdrawResult(0, 0);
        }
        UUID factId = userFactService.withdraw(userId, batchId, groupKey, factType);
        int withdrawn = (int) siblings.stream().filter(sibling -> sibling.question().withdrawAnswer()).count();
        int rejudged = rejudge(userId, List.of(new Answered(factId, withdrawn,
            rejudgeTargets(batchId, groupKey, siblings), contextVersion(siblings))));
        return new QuestionWithdrawResult(withdrawn, rejudged);
    }

    /**
     * Batch 의 PENDING 질문 중 factType 이 같은 그룹을 한 번에 답한다. 그룹(groupKey)마다 UserFact 를 하나 만들고,
     * 모든 답을 기록한 뒤 영향받는 거래를 한 번씩만 재판정한다. 그룹마다 재판정하면 앞 그룹의 재판정이
     * 같은 거래의 다른 질문을 취소해 뒤 그룹의 답을 기록할 수 없다.
     * 소명 대기 거래의 질문이 섞인 그룹은 value 가 불가 추정을 확정하는 답일 때만 함께 답한다(QuestionGroup.bulkAnswerable).
     * 불가를 푸는 답(업무미팅 등)을 소명 없이 한꺼번에 넣지 않게 하려는 것이다.
     */
    @Transactional
    public BulkAnswerResult bulkAnswer(UUID userId, UUID batchId, String factType, String value) {
        return bulkAnswer(userId, batchId, factType, value, null, QuestionScope.ALL);
    }

    /**
     * merchants 가 있으면 그 가맹점(merchantNorm)의 그룹만 답하고 출처를 ASSISTANT 로 남긴다. 사용자가 가맹점을 집어
     * 말한 답을 비서 카드로 적용하는 경로다(agent-secretary.md 3.3). scope 는 요일·기간·금액 범위이고, 거래가 모두 범위 안인
     * 그룹만 답한다. 가맹점·범위 밖 그룹은 skippedCount 로 센다.
     */
    @Transactional
    public BulkAnswerResult bulkAnswer(
        UUID userId, UUID batchId, String factType, String value, Set<String> merchants, QuestionScope scope
    ) {
        // 대상을 읽기 전에 사용자 락을 잡는다. 락 없이 읽으면 그사이 단건 응답이 대상 질문을 취소해 기록할 질문이 사라진다.
        limitSettlement.lockUser(userId);
        if (!batchRepository.existsByIdAndUserId(batchId, userId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BATCH_NOT_FOUND", "업로드를 찾을 수 없습니다.");
        }
        List<Question> questions = queryService.find(userId, batchId, null);
        // 이력(상태 무관)에 없는 factType 만 에러다. 이력이 있는데 대상이 0건이면 answeredCount = 0 (api.md 3.11)
        if (questions.stream().noneMatch(question -> question.factType().equals(factType))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "UNKNOWN_FACT_TYPE", "알 수 없는 질문 종류입니다.");
        }
        List<QuestionGroup> pending = QuestionGroup.group(questions.stream()
            .filter(question -> question.status() == QuestionStatus.PENDING)
            .toList());
        List<QuestionGroup> sameType = pending.stream()
            .filter(group -> group.factType().equals(factType))
            .filter(group -> merchants == null || merchants.contains(group.merchant()))
            .filter(scope::covers)
            .toList();
        AnswerSource source = merchants == null ? AnswerSource.BULK : AnswerSource.ASSISTANT;
        List<QuestionGroup> targets = sameType.stream().filter(group -> group.bulkAnswerable(value, rules)).toList();
        if (targets.stream().flatMap(group -> group.questions().stream())
            .anyMatch(question -> !question.options().isEmpty() && !question.options().contains(value))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ANSWER_VALUE",
                "모든 대상 질문이 허용하는 값이 아닙니다.");
        }

        List<Answered> answered = recordAll(userId, batchId, targets.stream()
            .map(group -> new AnswerToRecord(group.groupKey(), factType, value, source, null))
            .toList());
        int rejudged = rejudge(userId, answered);
        // 재판정은 다른 revision 의 대기 질문을 bulk update 로 취소한다(DB 에만 반영). 앞에서 읽은 질문 엔티티가
        // PENDING 으로 남아 있으면 미해소 집계에 섞이므로, 반영한 뒤 비우고 다시 읽는다.
        questionRepository.flushAndClear();
        // answeredCount 는 PENDING 에서 바꾼 수다. 함께 다시 답한 ANSWERED 형제는 세지 않는다(api.md 3.11, 단건과 다름)
        return new BulkAnswerResult(
            questionCount(targets),
            questionCount(pending) - questionCount(sameType),
            questionCount(sameType) - questionCount(targets),
            answered.stream().map(Answered::factId).toList(),
            rejudged,
            PendingTotal.of(queryService.find(userId, batchId, null))
        );
    }

    /**
     * 여러 그룹의 답을 한 트랜잭션에 기록하고 영향받는 거래를 한 번씩만 재판정한다 (api.md 3.10 묶음 응답).
     * 그룹마다 3.10 을 부르면 요청마다 재판정이 돌고 중간에 일부만 저장될 수 있다. 하나라도 맞지 않으면 아무것도 바꾸지 않는다.
     * 항목마다 3.10 과 같은 검사를 하고, 모두 한 Batch 여야 하며 같은 그룹을 두 번 담을 수 없다.
     */
    @Transactional
    public BatchAnswerResult answerAll(UUID userId, List<BatchAnswer> answers) {
        if (answers.stream().anyMatch(answer ->
            answer.source() == AnswerSource.BULK || (answer.source() == AnswerSource.MEMORY) != (answer.evidence() != null))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "요청 값이 올바르지 않습니다.");
        }
        limitSettlement.lockUser(userId);
        List<UUID> allIds = answers.stream().flatMap(answer -> answer.questionIds().stream()).toList();
        Map<UUID, AnswerTargetRef> found = findAnswerTargetRefMap(allIds, userId);
        Set<List<String>> groups = new HashSet<>();
        Set<UUID> batches = new HashSet<>();
        List<AnswerTargetRef> firsts = new ArrayList<>();
        for (BatchAnswer answer : answers) {
            List<AnswerTargetRef> requested = answer.questionIds().stream().map(found::get).toList();
            validateAnswerableRefs(requested, answer.value());
            if (answer.source() == AnswerSource.MEMORY
                && requested.stream().anyMatch(target -> !target.isPending())) {
                throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "이미 답한 질문은 기억으로 채우지 않습니다.");
            }
            AnswerTargetRef first = requested.getFirst();
            batches.add(first.batchId());
            if (!groups.add(List.of(first.groupKey(), first.factType()))) {
                throw new ApiException(HttpStatus.CONFLICT, "QUESTION_GROUP_MISMATCH", "같은 질문을 두 번 답할 수 없습니다.");
            }
            firsts.add(first);
        }
        if (batches.size() > 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "QUESTIONS_FROM_DIFFERENT_BATCHES",
                "서로 다른 업로드의 질문을 함께 답할 수 없습니다.");
        }
        UUID batchId = firsts.getFirst().batchId();
        List<AnswerToRecord> toRecord = new ArrayList<>(answers.size());
        for (int i = 0; i < answers.size(); i++) {
            BatchAnswer answer = answers.get(i);
            AnswerTargetRef first = firsts.get(i);
            toRecord.add(new AnswerToRecord(
                first.groupKey(), first.factType(),
                answer.value(), answer.source(), answer.evidence()));
        }
        List<Answered> answered = recordAll(userId, batchId, toRecord);
        int rejudged = rejudge(userId, answered);
        return new BatchAnswerResult(answered.stream().mapToInt(Answered::questionCount).sum(),
            answered.stream().map(Answered::factId).toList(), rejudged);
    }

    /**
     * 여러 그룹의 답을 한 트랜잭션에 취소하고 영향받는 거래를 한 번씩만 재판정한다 (api.md 3.10 묶음 답 취소).
     */
    @Transactional
    public QuestionWithdrawResult withdrawAll(UUID userId, List<List<UUID>> questionIdGroups) {
        limitSettlement.lockUser(userId);
        List<AnswerTargetRef> firsts = validateWithdrawGroups(userId, questionIdGroups);
        UUID batchId = firsts.getFirst().batchId();
        Map<List<String>, List<SiblingRef>> siblingsByKey = nonCanceledSiblingsByKey(batchId);
        List<AnswerTargetRef> toWithdraw = firsts.stream()
            .filter(first -> hasAnsweredSibling(siblingsByKey, first))
            .toList();
        if (toWithdraw.isEmpty()) {
            return new QuestionWithdrawResult(0, 0);
        }
        Map<String, List<UUID>> merchantTargets = merchantTargetsByName(
            batchId, toWithdraw.stream().map(AnswerTargetRef::groupKey).toList());
        List<UUID> factIds = userFactService.withdrawAll(userId, batchId, toWithdraw.stream()
            .map(first -> new FactKey(first.groupKey(), first.factType()))
            .toList());
        List<UUID> answeredQuestionIds = new ArrayList<>();
        List<Answered> withdrawnAnswered = buildWithdrawnAnswered(
            toWithdraw, factIds, siblingsByKey, merchantTargets, answeredQuestionIds);
        questionRepository.withdrawAnswers(answeredQuestionIds);
        questionRepository.flushAndClear();
        int rejudged = rejudge(userId, withdrawnAnswered);
        return new QuestionWithdrawResult(answeredQuestionIds.size(), rejudged);
    }

    private List<AnswerTargetRef> validateWithdrawGroups(UUID userId, List<List<UUID>> questionIdGroups) {
        List<UUID> allIds = questionIdGroups.stream().flatMap(List::stream).toList();
        Map<UUID, AnswerTargetRef> found = findAnswerTargetRefMap(allIds, userId);
        Set<List<String>> groups = new HashSet<>();
        Set<UUID> batches = new HashSet<>();
        List<AnswerTargetRef> firsts = new ArrayList<>(questionIdGroups.size());
        for (List<UUID> questionIds : questionIdGroups) {
            List<AnswerTargetRef> requested = questionIds.stream().map(found::get).toList();
            validateOneGroupRefs(requested);
            if (requested.stream().allMatch(AnswerTargetRef::isCanceled)) {
                throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "취소된 질문은 답을 취소할 수 없습니다.");
            }
            AnswerTargetRef first = requested.getFirst();
            batches.add(first.batchId());
            if (!groups.add(List.of(first.groupKey(), first.factType()))) {
                throw new ApiException(HttpStatus.CONFLICT, "QUESTION_GROUP_MISMATCH", "같은 질문을 두 번 취소할 수 없습니다.");
            }
            firsts.add(first);
        }
        if (batches.size() > 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "QUESTIONS_FROM_DIFFERENT_BATCHES",
                "서로 다른 업로드의 질문을 함께 취소할 수 없습니다.");
        }
        return firsts;
    }

    private static boolean hasAnsweredSibling(
        Map<List<String>, List<SiblingRef>> siblingsByKey, AnswerTargetRef first
    ) {
        return siblingsByKey.getOrDefault(List.of(first.groupKey(), first.factType()), List.of())
            .stream()
            .anyMatch(sibling -> "ANSWERED".equals(sibling.status()));
    }

    private static List<Answered> buildWithdrawnAnswered(
        List<AnswerTargetRef> toWithdraw,
        List<UUID> factIds,
        Map<List<String>, List<SiblingRef>> siblingsByKey,
        Map<String, List<UUID>> merchantTargets,
        List<UUID> answeredQuestionIds
    ) {
        List<Answered> withdrawnAnswered = new ArrayList<>(toWithdraw.size());
        for (int i = 0; i < toWithdraw.size(); i++) {
            AnswerTargetRef first = toWithdraw.get(i);
            List<SiblingRef> siblings = siblingsByKey.getOrDefault(
                List.of(first.groupKey(), first.factType()), List.of());
            int groupWithdrawn = 0;
            Set<UUID> targets = new HashSet<>();
            for (SiblingRef sibling : siblings) {
                if ("ANSWERED".equals(sibling.status())) {
                    answeredQuestionIds.add(sibling.questionId());
                    groupWithdrawn += 1;
                }
                targets.add(sibling.transactionId());
            }
            addMerchantTargets(targets, first.groupKey(), merchantTargets);
            int version = siblings.stream().mapToInt(SiblingRef::contextVersion).max().orElseThrow();
            withdrawnAnswered.add(new Answered(factIds.get(i), groupWithdrawn, targets, version));
        }
        return withdrawnAnswered;
    }

    /**
     * 같은 Batch 의 여러 그룹 답을 한 번에 기록한다. 그룹마다 UserFact 저장·형제 조회를 부르면
     * 쿼리마다 Hibernate 가 영속성 컨텍스트를 flush 해 그룹 수의 제곱으로 느려진다.
     */
    private List<Answered> recordAll(UUID userId, UUID batchId, List<AnswerToRecord> items) {
        if (items.isEmpty()) {
            return List.of();
        }
        Map<List<String>, List<SiblingRef>> siblingsByKey = nonCanceledSiblingsByKey(batchId);
        Map<String, List<UUID>> merchantTargets = merchantTargetsByName(
            batchId, items.stream().map(AnswerToRecord::groupKey).toList());
        List<UUID> factIds = userFactService.saveAll(userId, batchId, items.stream()
            .map(item -> new UserFactPersistenceService.FactToSave(
                new UserFact(item.groupKey(), item.factType(), Map.of("value", item.value())),
                item.source(),
                item.evidence()))
            .toList());
        OffsetDateTime now = OffsetDateTime.now(clock);
        Map<UUID, UUID> factIdByQuestionId = new LinkedHashMap<>();
        List<Answered> answered = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            AnswerToRecord item = items.get(i);
            UUID factId = factIds.get(i);
            List<SiblingRef> siblings = siblingsByKey.getOrDefault(
                List.of(item.groupKey(), item.factType()), List.of());
            Set<UUID> targets = new HashSet<>();
            for (SiblingRef sibling : siblings) {
                factIdByQuestionId.put(sibling.questionId(), factId);
                targets.add(sibling.transactionId());
            }
            addMerchantTargets(targets, item.groupKey(), merchantTargets);
            int version = siblings.stream().mapToInt(SiblingRef::contextVersion).max().orElseThrow();
            answered.add(new Answered(factId, siblings.size(), targets, version));
        }
        questionRepository.recordAnswers(factIdByQuestionId, now);
        // 새 UserFact 와 ANSWERED 전환을 DB 에 반영하고 영속성 컨텍스트를 비워 재판정 쿼리가 밀리지 않게 한다.
        questionRepository.flushAndClear();
        return answered;
    }

    private Map<List<String>, List<SiblingRef>> nonCanceledSiblingsByKey(UUID batchId) {
        return questionRepository.findNonCanceledRefsInBatch(batchId)
            .stream()
            .collect(Collectors.groupingBy(
                ref -> List.of(ref.groupKey(), ref.factType())));
    }

    private Map<String, List<UUID>> merchantTargetsByName(UUID batchId, List<String> groupKeys) {
        Map<String, List<UUID>> merchantTargets = new HashMap<>();
        for (String groupKey : groupKeys) {
            if (groupKey.startsWith(MERCHANT_SCOPE)) {
                String merchant = groupKey.substring(MERCHANT_SCOPE.length());
                merchantTargets.computeIfAbsent(
                    merchant, name -> transactionRepository.findJudgedTargetIdsByMerchant(batchId, name));
            }
        }
        return merchantTargets;
    }

    private static void addMerchantTargets(
        Set<UUID> targets, String groupKey, Map<String, List<UUID>> merchantTargets
    ) {
        if (groupKey.startsWith(MERCHANT_SCOPE)) {
            targets.addAll(merchantTargets.getOrDefault(
                groupKey.substring(MERCHANT_SCOPE.length()), List.of()));
        }
    }

    /**
     * 2. UserFact 새 version → 3. 같은 Batch·groupKey·factType 질문을 모두 이 답으로. 재판정할 거래를 모아 돌려준다.
     */
    private Answered record(
        UUID userId, UUID batchId, String groupKey, String factType, String value, AnswerSource source,
        String evidence
    ) {
        // 사용자 락을 잡는다. 재판정이 잡는 거래 락보다 먼저여야 한다(UserFactPersistenceService.nextVersion).
        UUID factId = userFactService.save(userId, batchId,
            new UserFact(groupKey, factType, Map.of("value", value)), source, evidence);

        List<AnswerTarget> siblings = questionRepository.findSiblings(batchId, groupKey, factType);
        OffsetDateTime now = OffsetDateTime.now(clock);
        siblings.forEach(sibling -> sibling.question().recordAnswer(factId, now));

        return new Answered(factId, siblings.size(), rejudgeTargets(batchId, groupKey, siblings),
            contextVersion(siblings));
    }

    /** 4. 재판정할 거래. 그룹 질문이 걸린 거래와, 가맹점 단위면 그 가맹점의 판정한 적 있는 판정 대상 거래. */
    private Set<UUID> rejudgeTargets(UUID batchId, String groupKey, List<AnswerTarget> siblings) {
        Set<UUID> targets = new HashSet<>();
        siblings.forEach(sibling -> targets.add(sibling.transactionId()));
        if (groupKey.startsWith(MERCHANT_SCOPE)) {
            targets.addAll(transactionRepository.findJudgedTargetIdsByMerchant(
                batchId, groupKey.substring(MERCHANT_SCOPE.length())));
        }
        return targets;
    }

    /** 질문이 생긴 판정의 Context 로 재판정한다. 그룹 안에서 버전이 갈리면 가장 최근 것을 쓴다. */
    private static int contextVersion(List<AnswerTarget> siblings) {
        return siblings.stream().mapToInt(AnswerTarget::contextVersion).max().orElseThrow();
    }

    /**
     * 4~6. 재판정. 거래는 한 번씩만, 먼저 기록한 UserFact 를 origin 으로 판정한다. 일괄 응답에서 그룹 간 Context 버전이
     * 갈리면 가장 최근 것을 쓴다. 동시에 들어온 응답끼리 거래 락을 같은 순서로 잡도록 id 순으로 재판정한다.
     * 더 필요 없는 질문 취소(7)와 새 질문(8)은 재판정(JudgmentExecutor)이 한다.
     */
    private int rejudge(UUID userId, List<Answered> answered) {
        if (answered.isEmpty()) {
            return 0;
        }
        SortedMap<UUID, JudgmentOrigin> origins = new TreeMap<>();
        answered.forEach(each -> each.transactionIds().forEach(transactionId ->
            origins.putIfAbsent(transactionId, new JudgmentOrigin(JudgmentOriginType.USER_FACT, each.factId()))));
        int contextVersion = answered.stream().mapToInt(Answered::contextVersion).max().orElseThrow();
        executor.rejudge(userId, origins, contextVersion);
        return origins.size();
    }

    private static int questionCount(List<QuestionGroup> groups) {
        return groups.stream().mapToInt(QuestionGroup::count).sum();
    }

    private List<AnswerTarget> findRequested(UUID userId, List<UUID> questionIds) {
        List<AnswerTarget> requested = questionRepository.findAnswerTargets(questionIds, userId);
        if (requested.size() != new HashSet<>(questionIds).size()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "QUESTION_NOT_FOUND", "질문을 찾을 수 없습니다.");
        }
        return requested;
    }

    private Map<UUID, AnswerTargetRef> findAnswerTargetRefMap(List<UUID> allIds, UUID userId) {
        Map<UUID, AnswerTargetRef> found = questionRepository.findAnswerTargetRefs(allIds, userId).stream()
            .collect(Collectors.toMap(AnswerTargetRef::questionId, ref -> ref));
        if (found.size() != new HashSet<>(allIds).size()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "QUESTION_NOT_FOUND", "질문을 찾을 수 없습니다.");
        }
        return found;
    }

    private static void validateAnswerableRefs(List<AnswerTargetRef> requested, String value) {
        validateOneGroupRefs(requested);
        if (requested.stream().anyMatch(AnswerTargetRef::isCanceled)) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "취소된 질문에는 답할 수 없습니다.");
        }
        if (requested.stream().anyMatch(target -> !target.accepts(value))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ANSWER_VALUE", "선택지에 없는 값입니다.");
        }
    }

    private static void validateOneGroupRefs(List<AnswerTargetRef> requested) {
        AnswerTargetRef first = requested.getFirst();
        if (requested.stream().anyMatch(target -> !target.batchId().equals(first.batchId()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "QUESTIONS_FROM_DIFFERENT_BATCHES",
                "서로 다른 업로드의 질문을 함께 답할 수 없습니다.");
        }
        if (requested.stream().anyMatch(target ->
            !target.groupKey().equals(first.groupKey()) || !target.factType().equals(first.factType()))) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_GROUP_MISMATCH", "서로 다른 질문을 함께 답할 수 없습니다.");
        }
    }

    /** 요청한 질문이 한 그룹(같은 Batch·groupKey·factType)이고, 답할 수 있고, 값을 받는지 본다. */
    private static void validateAnswerable(List<AnswerTarget> requested, String value) {
        validateOneGroup(requested);
        if (requested.stream().anyMatch(target -> target.question().isCanceled())) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_NOT_ANSWERABLE", "취소된 질문에는 답할 수 없습니다.");
        }
        if (requested.stream().anyMatch(target -> !target.question().accepts(value))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ANSWER_VALUE", "선택지에 없는 값입니다.");
        }
    }

    /** 요청한 질문이 한 그룹(같은 Batch·groupKey·factType)인지 본다. 응답과 답 취소가 같이 쓴다. */
    private static void validateOneGroup(List<AnswerTarget> requested) {
        AnswerTarget first = requested.getFirst();
        if (requested.stream().anyMatch(target -> !target.batchId().equals(first.batchId()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "QUESTIONS_FROM_DIFFERENT_BATCHES",
                "서로 다른 업로드의 질문을 함께 답할 수 없습니다.");
        }
        if (requested.stream().anyMatch(target ->
            !target.question().groupKey().equals(first.question().groupKey())
                || !target.question().factType().equals(first.question().factType()))) {
            throw new ApiException(HttpStatus.CONFLICT, "QUESTION_GROUP_MISMATCH", "서로 다른 질문을 함께 답할 수 없습니다.");
        }
    }

    private record AnswerToRecord(
        String groupKey, String factType, String value, AnswerSource source, String evidence
    ) {
    }

    private record Answered(UUID factId, int questionCount, Set<UUID> transactionIds, int contextVersion) {
    }
}
