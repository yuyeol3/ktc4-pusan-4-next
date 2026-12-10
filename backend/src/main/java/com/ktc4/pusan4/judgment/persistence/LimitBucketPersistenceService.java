package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.limit.AnnualFinalizationPolicy;
import com.ktc4.pusan4.judgment.limit.FinalizationConditions;
import com.ktc4.pusan4.judgment.limit.FinalizationDecision;
import com.ktc4.pusan4.judgment.limit.LimitAllocation;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class LimitBucketPersistenceService {

    private final LimitBucketEntryRepository entryRepository;

    public LimitBucketPersistenceService(LimitBucketEntryRepository entryRepository) {
        this.entryRepository = entryRepository;
    }

    @Transactional
    public void replaceProvisional(
        UUID userId,
        int taxYear,
        String bucketCode,
        List<LimitAllocation> allocations
    ) {
        requireUniqueJudgments(allocations);
        entryRepository.deleteScope(userId, taxYear, bucketCode);
        entryRepository.insertProvisional(userId, taxYear, bucketCode, allocations);
    }

    @Transactional
    public void finalizeEntries(
        UUID userId,
        int taxYear,
        String bucketCode,
        FinalizationConditions conditions
    ) {
        FinalizationDecision decision = AnnualFinalizationPolicy.evaluate(conditions);
        if (!decision.ready()) {
            throw new IllegalStateException("Cannot finalize limit bucket: " + decision.reasons());
        }
        entryRepository.findEntries(userId, taxYear, bucketCode)
            .forEach(LimitBucketEntryEntity::finalizeEntry);
    }

    private static void requireUniqueJudgments(List<LimitAllocation> allocations) {
        Set<UUID> seen = new HashSet<>(allocations.size());
        for (LimitAllocation allocation : allocations) {
            if (!seen.add(allocation.judgmentId())) {
                throw new IllegalArgumentException(
                    "Duplicate judgment allocation: " + allocation.judgmentId()
                );
            }
        }
    }
}
