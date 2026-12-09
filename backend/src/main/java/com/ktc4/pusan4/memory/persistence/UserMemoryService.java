package com.ktc4.pusan4.memory.persistence;

import com.ktc4.pusan4.memory.domain.MemoryOperation;
import com.ktc4.pusan4.memory.domain.MemoryRules;
import com.ktc4.pusan4.memory.domain.MemoryUpdate;
import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.domain.UserMemoryRule;
import com.ktc4.pusan4.shared.UuidGenerator;
import com.ktc4.pusan4.shared.api.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Really 의 기억 (docs/agent-secretary.md 3.2). 사용자 소유이고, 탈퇴하면 FK ON DELETE CASCADE 가 지운다.
 * 쓰기는 AI 서버가 낸 작업을 {@link #apply} 가 검사해 반영하는 것과, 사용자가 화면에서 지우는 것뿐이다.
 */
@Service
public class UserMemoryService {

    private static final Logger log = LoggerFactory.getLogger(UserMemoryService.class);

    private final UserMemoryRepository memoryRepository;
    private final UserMemoryRuleRepository ruleRepository;
    private final UuidGenerator uuidGenerator;
    private final Clock clock;

    public UserMemoryService(
        UserMemoryRepository memoryRepository,
        UserMemoryRuleRepository ruleRepository,
        UuidGenerator uuidGenerator,
        Clock clock
    ) {
        this.memoryRepository = memoryRepository;
        this.ruleRepository = ruleRepository;
        this.uuidGenerator = uuidGenerator;
        this.clock = clock;
    }

    /** 넣은 순서. */
    @Transactional(readOnly = true)
    public List<UserMemory> list(UUID userId) {
        return memoryRepository.findByUserIdOrderByCreatedAtAscIdAsc(userId).stream()
            .map(UserMemoryEntity::toDomain)
            .toList();
    }

    /** 지정한 기억들만 넣은 순서대로 읽는다. 저장·수정 직후 규칙 컴파일 대상 조회에 쓴다. */
    @Transactional(readOnly = true)
    public List<UserMemory> listByIds(UUID userId, Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return memoryRepository.findByUserIdAndIdInOrderByCreatedAtAscIdAsc(userId, ids).stream()
            .map(UserMemoryEntity::toDomain)
            .toList();
    }

    /** 아직 규칙으로 컴파일되지 않은 기억(이전 버전 행이나 일시 실패). */
    @Transactional(readOnly = true)
    public List<UserMemory> listUncompiled(UUID userId) {
        return memoryRepository.findByUserIdAndRulesCompiledAtIsNullOrderByCreatedAtAscIdAsc(userId).stream()
            .map(UserMemoryEntity::toDomain)
            .toList();
    }

    /** 사용자의 모든 기억에 대해 DB 에 저장된 컴파일 규칙. 질문 화면 조회에서 LLM 없이 매칭할 때 쓴다. */
    @Transactional(readOnly = true)
    public List<UserMemoryRule> listRules(UUID userId, Collection<UUID> memoryIds) {
        if (memoryIds == null || memoryIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> ownedIds = memoryRepository.findByUserIdAndIdInOrderByCreatedAtAscIdAsc(userId, memoryIds).stream()
            .map(UserMemoryEntity::id)
            .collect(Collectors.toSet());
        if (ownedIds.isEmpty()) {
            return List.of();
        }
        return ruleRepository.findByMemoryIdInOrderByCreatedAtAscIdAsc(ownedIds).stream()
            .map(UserMemoryRuleEntity::toDomain)
            .toList();
    }

    /**
     * 컴파일 결과를 DB 에 저장하고 {@code rules_compiled_at} 을 찍는다.
     * 컴파일하는 사이에 지워지거나 수정된 기억은 덮어쓰지 않는다.
     */
    @Transactional
    public void saveCompiledRules(UUID userId, List<UserMemory> compiledMemories, List<UserMemoryRule> rules) {
        if (compiledMemories == null || compiledMemories.isEmpty()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Map<UUID, OffsetDateTime> expectedUpdatedAt = compiledMemories.stream()
            .collect(Collectors.toMap(UserMemory::id, UserMemory::updatedAt, (a, b) -> a));
        List<UserMemoryEntity> entities = memoryRepository
            .findByUserIdAndIdInOrderByCreatedAtAscIdAsc(userId, expectedUpdatedAt.keySet());
        Set<UUID> validIds = entities.stream()
            .filter(entity -> entity.updatedAt().toInstant().equals(expectedUpdatedAt.get(entity.id()).toInstant()))
            .map(UserMemoryEntity::id)
            .collect(Collectors.toSet());
        if (validIds.isEmpty()) {
            return;
        }
        ruleRepository.deleteByMemoryIdIn(validIds);
        List<UserMemoryRuleEntity> rows = rules.stream()
            .filter(rule -> validIds.contains(rule.memoryId()))
            .map(rule -> new UserMemoryRuleEntity(
                uuidGenerator.generate(), rule.memoryId(), rule.code(), rule.value(), rule.merchantKeywords(), now))
            .toList();
        if (!rows.isEmpty()) {
            ruleRepository.saveAll(rows);
        }
        entities.stream()
            .filter(entity -> validIds.contains(entity.id()))
            .forEach(entity -> entity.markCompiled(now));
    }

    /** 남의 기억은 없는 기억과 같은 404 다. 행을 지운다. 이미 이 기억을 근거로 한 답의 근거 문장은 답에 남는다. */
    @Transactional
    public void delete(UUID userId, UUID memoryId) {
        UserMemoryEntity entity = owned(userId, memoryId);
        ruleRepository.deleteByMemoryId(entity.id());
        memoryRepository.delete(entity);
    }

    /** 이 기억을 근거로 답할 때 답에 복사해 둘 사용자의 말. */
    @Transactional(readOnly = true)
    public String quoteOf(UUID userId, UUID memoryId) {
        return owned(userId, memoryId).toDomain().quote();
    }

    /**
     * AI 서버가 낸 기억 작업을 검사해 반영하고, 반영한 것만 돌려준다. 걸린 작업은 버리고 나머지는 반영한다.
     * message 는 이번 턴에 사용자가 보낸 메시지다. 모든 작업의 quote 가 여기 있어야 한다(MemoryRules).
     */
    @Transactional
    public List<MemoryUpdate> apply(UUID userId, String message, List<MemoryOperation> operations) {
        if (operations == null || operations.isEmpty()) {
            return List.of();
        }
        List<MemoryUpdate> applied = new ArrayList<>();
        for (MemoryOperation operation : operations.stream().limit(MemoryRules.MAX_OPERATIONS).toList()) {
            Optional<String> rejected = operation == null || operation.op() == null
                ? Optional.of("BAD_OPERATION")
                : apply(userId, message, operation, applied);
            // 내용은 로그에 남기지 않는다. 사용자가 한 말이다.
            rejected.ifPresent(reason -> log.info("memory operation rejected: {} {}",
                operation == null ? null : operation.op(), reason));
        }
        return applied;
    }

    private Optional<String> apply(UUID userId, String message, MemoryOperation operation, List<MemoryUpdate> applied) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<UserMemoryEntity> current = memoryRepository.findByUserIdOrderByCreatedAtAscIdAsc(userId);
        int total = current.stream().mapToInt(entity -> entity.fact().length()).sum();
        return switch (operation.op()) {
            case ADD -> {
                Optional<String> rejected = MemoryRules.checkFact(operation.fact(), operation.quote(), message);
                if (rejected.isPresent()) {
                    yield rejected;
                }
                String fact = operation.fact().strip();
                if (current.stream().anyMatch(entity -> entity.fact().equals(fact))) {
                    yield Optional.of("DUPLICATE");
                }
                if (current.size() >= MemoryRules.MAX_MEMORIES || total + fact.length() > MemoryRules.TOTAL_FACT_CHARS) {
                    yield Optional.of("MEMORY_FULL");
                }
                UUID id = uuidGenerator.generate();
                memoryRepository.save(new UserMemoryEntity(id, userId, fact, operation.quote().strip(), now));
                applied.add(new MemoryUpdate(MemoryOperation.Op.ADD, id, fact));
                yield Optional.empty();
            }
            case UPDATE -> {
                Optional<UserMemoryEntity> target = find(userId, operation.id());
                if (target.isEmpty()) {
                    yield Optional.of("MEMORY_NOT_FOUND");
                }
                Optional<String> rejected = MemoryRules.checkFact(operation.fact(), operation.quote(), message);
                if (rejected.isPresent()) {
                    yield rejected;
                }
                String fact = operation.fact().strip();
                if (total - target.get().fact().length() + fact.length() > MemoryRules.TOTAL_FACT_CHARS) {
                    yield Optional.of("MEMORY_FULL");
                }
                target.get().rewrite(fact, operation.quote().strip(), now);
                ruleRepository.deleteByMemoryId(target.get().id());
                applied.add(new MemoryUpdate(MemoryOperation.Op.UPDATE, operation.id(), fact));
                yield Optional.empty();
            }
            case DELETE -> {
                Optional<UserMemoryEntity> target = find(userId, operation.id());
                if (target.isEmpty()) {
                    yield Optional.of("MEMORY_NOT_FOUND");
                }
                Optional<String> rejected = MemoryRules.checkQuote(operation.quote(), message);
                if (rejected.isPresent()) {
                    yield rejected;
                }
                ruleRepository.deleteByMemoryId(target.get().id());
                memoryRepository.delete(target.get());
                applied.add(new MemoryUpdate(MemoryOperation.Op.DELETE, operation.id(), target.get().fact()));
                yield Optional.empty();
            }
        };
    }

    private Optional<UserMemoryEntity> find(UUID userId, UUID memoryId) {
        return memoryId == null ? Optional.empty() : memoryRepository.findByIdAndUserId(memoryId, userId);
    }

    private UserMemoryEntity owned(UUID userId, UUID memoryId) {
        return find(userId, memoryId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMORY_NOT_FOUND", "기억을 찾을 수 없습니다."));
    }
}
