package com.banco.transfer_service.idempotency;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, IdempotencyKeyId> {

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys
                (customer_id, idempotency_key, request_hash, status)
            VALUES
                (:customerId, :key, :requestHash, 'IN_PROGRESS')
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("customerId") UUID customerId,
            @Param("key") String key,
            @Param("requestHash") String requestHash
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))
    @Query("select k from IdempotencyKey k where k.id = :id")
    Optional<IdempotencyKey> findByIdForUpdate(@Param("id") IdempotencyKeyId id);
}
