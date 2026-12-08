package com.ktc4.pusan4.memory.persistence;

import com.ktc4.pusan4.memory.domain.MemoryOperation;
import com.ktc4.pusan4.memory.domain.MemoryRules;
import com.ktc4.pusan4.memory.domain.MemoryUpdate;
import com.ktc4.pusan4.memory.domain.UserMemory;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Really 의 기억 (docs/agent-secretary.md 3.2). 사용자 소유이고, 탈퇴하면 FK ON DELETE CASCADE 가 지운다.
 * 쓰기는 AI 서버가 낸 작업을 {@link #apply} 가 검사해 반영하는 것과, 사용자가 화면에서 지우는 것뿐이다.
 */
@Service
public class UserMemoryService {

    private static final Logger log = LoggerFactory.getLogger(UserMemoryService.class);

    private final UserMemoryRepository memoryRepository;
    private final UuidGenerator uuidGenerator;
    private final Clock clock;

    public UserMemoryService(UserMemoryRepository memoryRepository, UuidGenerator uuidGenerator, Clock clock) {
        this.memoryRepository = memoryRepository;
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

    /** 남의 기억은 없는 기억과 같은 404 다. 행을 지운다. 이미 이 기억을 근거로 한 답의 근거 문장은 답에 남는다. */
    @Transactional
    public void delete(UUID userId, UUID memoryId) {
        memoryRepository.delete(owned(userId, memoryId));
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
