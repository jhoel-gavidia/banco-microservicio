package com.banco.transfer_service.transfer.repository;

import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    Optional<Transfer> findByIdAndCustomerId(UUID id, UUID customerId);

    Page<Transfer> findAllByCustomerId(UUID customerId, Pageable pageable);

    Page<Transfer> findAllBy(Pageable pageable);

    @Query(value = """
            SELECT id FROM transfers
            WHERE status IN (:statuses)
              AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
              AND (lease_until IS NULL OR lease_until <= :now)
            ORDER BY created_at ASC, id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<UUID> findClaimableIds(
            @Param("statuses") Collection<String> statuses,
            @Param("now") Instant now,
            @Param("limit") int limit
    );

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE transfers
            SET lease_owner = :owner,
                lease_until = :leaseUntil
            WHERE id IN (:ids)
            """, nativeQuery = true)
    int claim(
            @Param("ids") Collection<UUID> ids,
            @Param("owner") String owner,
            @Param("leaseUntil") Instant leaseUntil
    );

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE transfers
            SET lease_owner = NULL,
                lease_until = NULL
            WHERE id = :id
              AND lease_owner = :owner
            """, nativeQuery = true)
    int releaseLease(@Param("id") UUID id, @Param("owner") String owner);

    long countByStatusAndUpdatedAtBefore(TransferStatus status, Instant cutoff);

    @Query("select min(t.updatedAt) from Transfer t where t.status = :status")
    Instant findOldestUpdatedAt(@Param("status") TransferStatus status);

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE transfers
            SET status = 'FAILED',
                failure_reason = :reason,
                next_attempt_at = NULL,
                lease_owner = NULL,
                lease_until = NULL,
                updated_at = now()
            WHERE id IN (
                SELECT id FROM transfers
                WHERE status = 'PENDING'
                  AND created_at < :cutoff
                  AND (lease_until IS NULL OR lease_until < :cutoff)
                ORDER BY created_at ASC, id ASC
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            """, nativeQuery = true)
    int expirePending(
            @Param("cutoff") Instant cutoff,
            @Param("reason") String reason,
            @Param("limit") int limit
    );
}
