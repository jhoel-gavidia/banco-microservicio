package com.banco.transfer_service.metrics;

import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TransferSagaMetricsTest {

    private final TransferRepository repository = mock(TransferRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private TransferSagaMetrics metrics;

    @BeforeEach
    void setUp() {
        metrics = new TransferSagaMetrics(repository, registry, Duration.ofMinutes(10));
    }

    @Test
    void refresh_exposesStuckCountAndOldestAge() {
        when(repository.countByStatusAndUpdatedAtBefore(
                eq(TransferStatus.COMPENSATING), any(Instant.class)
        )).thenReturn(3L);
        when(repository.findOldestUpdatedAt(TransferStatus.COMPENSATING))
                .thenReturn(Instant.now().minusSeconds(90));

        metrics.refresh();

        assertThat(gauge("transfers.compensating.stuck")).isEqualTo(3.0);
        assertThat(gauge("transfers.compensating.oldest.age.seconds"))
                .isBetween(89.0, 95.0);
    }

    @Test
    void refresh_withoutCompensations_resetsAgeToZero() {
        when(repository.findOldestUpdatedAt(TransferStatus.COMPENSATING)).thenReturn(null);

        metrics.refresh();

        assertThat(gauge("transfers.compensating.stuck")).isZero();
        assertThat(gauge("transfers.compensating.oldest.age.seconds")).isZero();
    }

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }
}
