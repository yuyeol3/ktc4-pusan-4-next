package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.domain.Citation;
import com.ktc4.pusan4.judgment.domain.Judgment;
import com.ktc4.pusan4.shared.UuidGenerator;
import jakarta.persistence.NoResultException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class JudgmentService {

    private final JudgmentRepository judgmentRepository;
    private final TransactionRecordRepository transactionRepository;
    private final StatuteVersionRepository statuteVersionRepository;
    private final JudgmentCitationRepository citationRepository;
    private final QuestionQueueRepository questionRepository;
    private final UnmatchedLogRepository unmatchedLogRepository;
    private final UuidGenerator uuidGenerator;

    public JudgmentService(
        JudgmentRepository judgmentRepository,
        TransactionRecordRepository transactionRepository,
        StatuteVersionRepository statuteVersionRepository,
        JudgmentCitationRepository citationRepository,
        QuestionQueueRepository questionRepository,
        UnmatchedLogRepository unmatchedLogRepository,
        UuidGenerator uuidGenerator
    ) {
        this.judgmentRepository = judgmentRepository;
        this.transactionRepository = transactionRepository;
        this.statuteVersionRepository = statuteVersionRepository;
        this.citationRepository = citationRepository;
        this.questionRepository = questionRepository;
        this.unmatchedLogRepository = unmatchedLogRepository;
        this.uuidGenerator = uuidGenerator;
    }

    /** 한 건만 저장하므로 조문 버전은 인용한 조문만 그때 읽는다. */
    @Transactional
    public UUID save(SaveJudgmentCommand command) {
        return save(command, statuteVersions(Set.of()));
    }

    /** 여러 건을 저장하는 쪽은 statuteVersions 를 한 번 만들어 넘겨 조문 버전을 건마다 다시 읽지 않는다. */
    @Transactional
    UUID save(SaveJudgmentCommand command, StatuteVersions statuteVersions) {
        Judgment judgment = command.judgment();
        UUID judgmentId = uuidGenerator.generate();
        judgmentRepository.save(new JudgmentEntity(
            judgmentId,
            command,
            nextRevision(command.transactionId())
        ));

        // 거래 락은 nextRevision 이 잡았다.
        transactionRepository.pointCurrentJudgmentUnlessOverridden(command.transactionId(), judgmentId);

        saveCitations(judgmentId, judgment.citations(), command.statuteEffectiveDate(), statuteVersions);
        judgment.questions().forEach(question ->
            questionRepository.save(new QuestionQueueEntity(
                uuidGenerator.generate(), judgmentId, question
            ))
        );
        if (judgment.unmatchedReason() != null) {
            requireUnmatchedContext(command);
            unmatchedLogRepository.save(new UnmatchedLogEntity(judgmentId, command));
        }
        return judgmentId;
    }

    /**
     * save 와 같은 판정들을 저장하되 쿼리를 건마다가 아니라 묶음에 한 번씩 보낸다(run 묶음 판정).
     * 부르는 쪽이 거래 락을 잡은 뒤에 부른다(TransactionRecordRepository.findAllByIdForUpdate).
     * 판정을 모두 넣은 뒤 질문을 넣는다. 테이블이 번갈아 나오면 Hibernate 의 INSERT 배치가 끊긴다.
     */
    @Transactional
    void saveAll(List<SaveJudgmentCommand> commands, StatuteVersions statuteVersions) {
        List<UUID> transactionIds = commands.stream().map(SaveJudgmentCommand::transactionId).toList();
        Map<UUID, Integer> latestRevisions = new HashMap<>();
        judgmentRepository.findLatestRevisions(transactionIds)
            .forEach(latest -> latestRevisions.put(latest.transactionId(), latest.revision()));

        Map<UUID, UUID> judgmentIds = new LinkedHashMap<>();
        Map<UUID, List<Long>> citations = new LinkedHashMap<>();
        List<QuestionQueueEntity> questions = new ArrayList<>();
        List<UnmatchedLogEntity> unmatchedLogs = new ArrayList<>();
        for (SaveJudgmentCommand command : commands) {
            Judgment judgment = command.judgment();
            UUID judgmentId = uuidGenerator.generate();
            int revision = latestRevisions.getOrDefault(command.transactionId(), 0) + 1;
            judgmentRepository.save(new JudgmentEntity(judgmentId, command, revision));
            judgmentIds.put(command.transactionId(), judgmentId);
            citations.put(judgmentId, judgment.citations().stream()
                .map(citation -> statuteVersions.effectiveVersionId(citation.statuteId(), command.statuteEffectiveDate()))
                .distinct()
                .toList());
            judgment.questions().forEach(question ->
                questions.add(new QuestionQueueEntity(uuidGenerator.generate(), judgmentId, question)));
            if (judgment.unmatchedReason() != null) {
                requireUnmatchedContext(command);
                unmatchedLogs.add(new UnmatchedLogEntity(judgmentId, command));
            }
        }
        questions.forEach(questionRepository::save);
        citationRepository.insertAll(citations);
        unmatchedLogs.forEach(unmatchedLogRepository::save);
        transactionRepository.pointCurrentJudgmentsUnlessOverridden(judgmentIds);
        questionRepository.cancelPendingOfOtherRevisions(transactionIds, judgmentIds.values());
    }

    // 락 획득 순서 불변식: user(app_user) → transaction. 여기서 잡는 transaction 락은
    // 항상 user 락(UserFactPersistenceService.nextVersion) 다음에만 잡는다(데드락 방지).
    private int nextRevision(UUID transactionId) {
        transactionRepository.findByIdForUpdate(transactionId)
            .orElseThrow(NoResultException::new);
        return judgmentRepository.findNextRevision(transactionId);
    }

    /** statuteIds 의 버전 기간을 지금 한 번에 읽어 둔다. 목록에 없는 조문은 인용할 때 읽는다. */
    StatuteVersions statuteVersions(Set<String> statuteIds) {
        return new StatuteVersions(statuteVersionRepository, statuteIds);
    }

    private void saveCitations(
        UUID judgmentId, List<Citation> citations, LocalDate effectiveDate, StatuteVersions statuteVersions
    ) {
        List<Long> versionIds = citations.stream()
            .map(citation -> statuteVersions.effectiveVersionId(citation.statuteId(), effectiveDate))
            .toList();
        if (!versionIds.isEmpty()) {
            citationRepository.insertAll(judgmentId, versionIds);
        }
    }

    private static void requireUnmatchedContext(SaveJudgmentCommand command) {
        Objects.requireNonNull(command.merchantCategory(), "merchantCategory is required for unmatched log");
        Objects.requireNonNull(command.merchantRaw(), "merchantRaw is required for unmatched log");
        Objects.requireNonNull(command.industryCode(), "industryCode is required for unmatched log");
    }
}
