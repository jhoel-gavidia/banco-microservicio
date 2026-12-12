package com.banco.transfer_service.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Reclama eventos pendientes respetando el orden por agregado: un evento no
     * se puede reclamar si otro anterior del mismo aggregate_id sigue sin
     * publicarse. El lease evita que dos instancias publiquen el mismo evento y
     * expira si el worker muere, permitiendo reintentarlo.
     */
    @Query(value = """
            SELECT * FROM outbox_events oe
            WHERE oe.published_at IS NULL
              AND oe.dead_lettered_at IS NULL
              AND oe.next_attempt_at <= :now
              AND (oe.claimed_until IS NULL OR oe.claimed_until <= :now)
              AND NOT EXISTS (
                  SELECT 1 FROM outbox_events prior
                  WHERE prior.aggregate_id = oe.aggregate_id
                    AND prior.sequence_no < oe.sequence_no
                    AND prior.published_at IS NULL
              )
            ORDER BY oe.sequence_no
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> claimPending(@Param("now") Instant now, @Param("limit") int limit);

    @Query("""
            SELECT COUNT(e) FROM OutboxEvent e
            WHERE e.publishedAt IS NULL AND e.deadLetteredAt IS NULL
            """)
    long countPending();

    @Query("""
            SELECT MIN(e.createdAt) FROM OutboxEvent e
            WHERE e.publishedAt IS NULL AND e.deadLetteredAt IS NULL
            """)
    Instant findOldestPendingCreatedAt();

    @Query("SELECT COUNT(e) FROM OutboxEvent e WHERE e.deadLetteredAt IS NOT NULL")
    long countDeadLettered();

    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM outbox_events
            WHERE id IN (
                SELECT id FROM outbox_events
                WHERE (published_at IS NOT NULL AND published_at < :publishedBefore)
                   OR (dead_lettered_at IS NOT NULL AND dead_lettered_at < :deadLetteredBefore)
                ORDER BY sequence_no
                LIMIT :limit
            )
            """, nativeQuery = true)
    int purge(
            @Param("publishedBefore") Instant publishedBefore,
            @Param("deadLetteredBefore") Instant deadLetteredBefore,
            @Param("limit") int limit
    );
}
