package com.ktc4.pusan4.memory.persistence;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface UserMemoryRepository extends Repository<UserMemoryEntity, UUID> {

    UserMemoryEntity save(UserMemoryEntity entity);

    void delete(UserMemoryEntity entity);

    Optional<UserMemoryEntity> findByIdAndUserId(UUID id, UUID userId);

    List<UserMemoryEntity> findByUserIdOrderByCreatedAtAscIdAsc(UUID userId);
}
