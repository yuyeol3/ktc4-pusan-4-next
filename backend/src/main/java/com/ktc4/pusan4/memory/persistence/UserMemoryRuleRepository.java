package com.ktc4.pusan4.memory.persistence;

import org.springframework.data.repository.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

interface UserMemoryRuleRepository extends Repository<UserMemoryRuleEntity, UUID> {

    List<UserMemoryRuleEntity> saveAll(Iterable<UserMemoryRuleEntity> entities);

    List<UserMemoryRuleEntity> findByMemoryIdInOrderByCreatedAtAscIdAsc(Collection<UUID> memoryIds);

    void deleteByMemoryId(UUID memoryId);

    void deleteByMemoryIdIn(Collection<UUID> memoryIds);
}
