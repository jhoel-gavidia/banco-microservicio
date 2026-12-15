package com.banco.account_service.idempotency;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, IdempotencyKeyId> {

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys
                (customer_id, account_id, idempotency_key, request_hash, status)
            VALUES
                (:customerId, :accountId, :key, :requestHash, 'IN_PROGRESS')
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("customerId") UUID customerId,
            @Param("accountId") UUID accountId,
            @Param("key") String key,
            @Param("requestHash") String requestHash
    );

    @Query("select min(k.createdAt) from IdempotencyKey k")
    Instant findOldestCreatedAt();

    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM idempotency_keys
            WHERE ctid IN (
                SELECT ctid FROM idempotency_keys
                WHERE created_at < :before
                ORDER BY created_at
                LIMIT :limit
            )
            """, nativeQuery = true)
    int purge(@Param("before") Instant before, @Param("limit") int limit);
}
