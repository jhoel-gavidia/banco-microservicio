package com.banco.transfer_service.transfer.repository;

import com.banco.transfer_service.support.PostgresIntegrationTest;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferRepositoryIT extends PostgresIntegrationTest {

    private static final UUID CUSTOMER_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

    @Autowired
    private TransferRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM outbox_events");
        jdbcTemplate.update("DELETE FROM transfer_receipts");
        jdbcTemplate.update("DELETE FROM idempotency_keys");
        jdbcTemplate.update("DELETE FROM transfers");
    }

    @Test
    void expirePending_marksOnlyOldPendingWithoutActiveLease() {
        UUID oldPending = insertTransfer(TransferStatus.PENDING, Instant.now().minus(2, ChronoUnit.DAYS), null);
        UUID freshPending = insertTransfer(TransferStatus.PENDING, Instant.now().minus(1, ChronoUnit.HOURS), null);
        UUID leasedPending = insertTransfer(TransferStatus.PENDING, Instant.now().minus(2, ChronoUnit.DAYS), Instant.now().plusSeconds(60));
        UUID oldDebited = insertTransfer(TransferStatus.DEBITED, Instant.now().minus(2, ChronoUnit.DAYS), null);

        int updated = repository.expirePending(Instant.now().minus(1, ChronoUnit.DAYS), "expired_pending_ttl", 100);

        assertThat(updated).isEqualTo(1);
        assertThat(repository.findById(oldPending).orElseThrow().getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(repository.findById(oldPending).orElseThrow().getFailureReason()).isEqualTo("expired_pending_ttl");
        assertThat(repository.findById(freshPending).orElseThrow().getStatus()).isEqualTo(TransferStatus.PENDING);
        assertThat(repository.findById(leasedPending).orElseThrow().getStatus()).isEqualTo(TransferStatus.PENDING);
        assertThat(repository.findById(oldDebited).orElseThrow().getStatus()).isEqualTo(TransferStatus.DEBITED);
    }

    private UUID insertTransfer(TransferStatus status, Instant createdAt, Instant leaseUntil) {
        Transfer transfer = Transfer.initiate(
                CUSTOMER_ID,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Money.of(new BigDecimal("10.00"), "EUR"),
                "ref-" + UUID.randomUUID(),
                "corr-" + UUID.randomUUID()
        );
        transfer = repository.saveAndFlush(transfer);
        jdbcTemplate.update(
                "UPDATE transfers SET status = ?, created_at = ?, updated_at = ?, lease_until = ?, next_attempt_at = NULL, lease_owner = NULL WHERE id = ?",
                status.name(),
                Timestamp.from(createdAt),
                Timestamp.from(createdAt),
                leaseUntil == null ? null : Timestamp.from(leaseUntil),
                transfer.getId()
        );
        return transfer.getId();
    }
}
