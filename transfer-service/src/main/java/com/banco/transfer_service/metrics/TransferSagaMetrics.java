package com.banco.transfer_service.metrics;

import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Expone el estado de las compensaciones que llevan demasiado tiempo sin
 * resolverse. Se refresca periodicamente en lugar de consultar la base en cada
 * scrape de metricas.
 */
@Component
public class TransferSagaMetrics {

    private final TransferRepository repository;
    private final Duration stuckThreshold;
    private final AtomicLong stuck = new AtomicLong();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();

    public TransferSagaMetrics(
            TransferRepository repository,
            MeterRegistry registry,
            @Value("${transfer.orchestrator.stuck-threshold:10m}") Duration stuckThreshold
    ) {
        this.repository = repository;
        this.stuckThreshold = stuckThreshold;
        Gauge.builder("transfers.compensating.stuck", stuck, AtomicLong::get)
                .description("Compensaciones que superan el umbral de atascadas")
                .register(registry);
        Gauge.builder(
                        "transfers.compensating.oldest.age.seconds",
                        oldestAgeSeconds,
                        AtomicLong::get
                )
                .description("Edad de la compensacion mas antigua, en segundos")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${transfer.orchestrator.metrics-refresh-interval:10s}")
    public void refresh() {
        Instant cutoff = Instant.now().minus(stuckThreshold);
        stuck.set(repository.countByStatusAndUpdatedAtBefore(
                TransferStatus.COMPENSATING, cutoff
        ));

        Instant oldest = repository.findOldestUpdatedAt(TransferStatus.COMPENSATING);
        if (oldest == null) {
            oldestAgeSeconds.set(0);
            return;
        }
        Duration age = Duration.between(oldest, Instant.now());
        oldestAgeSeconds.set(Math.max(0, age.getSeconds()));
    }
}
