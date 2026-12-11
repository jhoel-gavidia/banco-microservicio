package com.banco.transfer_service.transfer.repository;

import com.banco.transfer_service.support.PostgresIntegrationTest;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferSagaRepositoryIT extends PostgresIntegrationTest {

    @Autowired
    private TransferRepository repository;

    @Test
    void manualReviewStatusAndAttemptsArePersisted() {
        Transfer transfer = newTransfer();
        transfer.scheduleRetry(Instant.now().plusSeconds(30), "timeout");
        transfer.markManualReview("ambiguous credit");

        Transfer saved = repository.saveAndFlush(transfer);
        Transfer reloaded = repository.findById(saved.getId()).orElseThrow();

        assertThat(reloaded.getStatus()).isEqualTo(TransferStatus.MANUAL_REVIEW);
        assertThat(reloaded.getAttempts()).isEqualTo(1);
        assertThat(reloaded.getNextAttemptAt()).isNull();
        assertThat(reloaded.getFailureReason()).isEqualTo("ambiguous credit");
    }

    @Test
    void stuckCompensationsAreMeasuredFromUpdatedAt() {
        Transfer transfer = newTransfer();
        transfer.markDebited();
        transfer.markCompensating("credit rejected");
        repository.saveAndFlush(transfer);

        Instant cutoff = Instant.now().plusSeconds(5);

        assertThat(repository.countByStatusAndUpdatedAtBefore(
                TransferStatus.COMPENSATING, cutoff
        )).isGreaterThanOrEqualTo(1);
        assertThat(repository.findOldestUpdatedAt(TransferStatus.COMPENSATING)).isNotNull();
    }

    private Transfer newTransfer() {
        return Transfer.initiate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Money.of(new BigDecimal("10.00"), "EUR"),
                "TRX-IT",
                "corr-it"
        );
    }
}
