package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.limit.LimitAllocation;

import java.util.List;
import java.util.UUID;

interface LimitBucketEntryRepositoryCustom {

    void insertProvisional(UUID userId, int taxYear, String bucketCode, List<LimitAllocation> allocations);
}
