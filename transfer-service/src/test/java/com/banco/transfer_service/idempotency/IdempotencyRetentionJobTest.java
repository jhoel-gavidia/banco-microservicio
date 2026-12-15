package com.banco.transfer_service.idempotency;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IdempotencyRetentionJobTest {

    @Test
    void purge_deletesInBatchesAndRecordsMetric() {
        IdempotencyKeyRepository repository = mock(IdempotencyKeyRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        IdempotencyMetrics metrics = new IdempotencyMetrics(repository, registry);
        when(repository.purge(any(Instant.class), eq(2))).thenReturn(2, 0);

        IdempotencyRetentionJob job = new IdempotencyRetentionJob(repository, metrics);
        ReflectionTestUtils.setField(job, "ttl", Duration.ofDays(7));
        ReflectionTestUtils.setField(job, "batchSize", 2);

        job.purge();

        verify(repository, times(2)).purge(any(Instant.class), eq(2));
        assertThat(registry.get("idempotency.keys.purged").counter().count()).isEqualTo(2.0);
    }
}
