package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.metrics.TransferMetrics;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransferRetentionJobTest {

    @Test
    void purge_expiresOldPendingInBatchesAndRecordsMetric() {
        TransferRepository repository = mock(TransferRepository.class);
        TransferMetrics metrics = mock(TransferMetrics.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        when(repository.expirePending(any(Instant.class), eq("expired_pending_ttl"), eq(2)))
                .thenReturn(2, 1);

        TransferRetentionJob job = new TransferRetentionJob(
                repository, metrics, registry, Duration.ofHours(24), 2);

        job.purge();

        verify(repository, org.mockito.Mockito.times(2))
                .expirePending(any(Instant.class), eq("expired_pending_ttl"), eq(2));
        assertThat(registry.get("transfers.pending.expired").counter().count()).isEqualTo(3.0);
    }

    @Test
    void refresh_reportsOldestPendingAge() {
        TransferRepository repository = mock(TransferRepository.class);
        TransferMetrics metrics = mock(TransferMetrics.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        when(repository.findOldestUpdatedAt(TransferStatus.PENDING))
                .thenReturn(Instant.now().minusSeconds(90));

        TransferRetentionJob job = new TransferRetentionJob(
                repository, metrics, registry, Duration.ofHours(24), 100);
        job.refresh();

        assertThat(registry.get("transfers.pending.oldest.age.seconds").gauge().value())
                .isBetween(89.0, 95.0);
    }
}
