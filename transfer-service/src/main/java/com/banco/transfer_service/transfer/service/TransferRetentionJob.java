package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.metrics.TransferMetrics;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Component
@ConditionalOnProperty(
        name = "transfer.retention.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class TransferRetentionJob {

    private final TransferRepository repository;
    private final TransferMetrics metrics;
    private final Duration pendingTtl;
    private final int batchSize;
    private final AtomicLong oldestPendingAgeSeconds = new AtomicLong();
    private final Counter expired;

    public TransferRetentionJob(
            TransferRepository repository,
            TransferMetrics metrics,
            MeterRegistry registry,
            @Value("${transfer.retention.pending-ttl:24h}") Duration pendingTtl,
            @Value("${transfer.retention.batch-size:100}") int batchSize
    ) {
        this.repository = repository;
        this.metrics = metrics;
        this.pendingTtl = pendingTtl;
        this.batchSize = batchSize;
        this.expired = Counter.builder("transfers.pending.expired")
                .description("Transferencias PENDING expiradas por TTL")
                .register(registry);
        Gauge.builder("transfers.pending.oldest.age.seconds", oldestPendingAgeSeconds, AtomicLong::get)
                .description("Edad de la transferencia PENDING mas antigua")
                .register(registry);
    }

    @Scheduled(fixedDelayString = "${transfer.retention.purge-interval:10m}")
    public void purge() {
        Instant cutoff = Instant.now().minus(pendingTtl);
        try {
            int total = 0;
            int updated;
            do {
                updated = repository.expirePending(cutoff, "expired_pending_ttl", batchSize);
                total += updated;
            } while (updated == batchSize);
            if (total > 0) {
                expired.increment(total);
                log.info("Expiracion de transfers PENDING marco {} como FAILED", total);
            }
        } catch (Exception ex) {
            log.error("No se pudo expirar transfers PENDING antiguas", ex);
        }
    }

    @Scheduled(fixedDelayString = "${transfer.retention.metrics-refresh-interval:60s}")
    public void refresh() {
        Instant oldest = repository.findOldestUpdatedAt(TransferStatus.PENDING);
        if (oldest == null) {
            oldestPendingAgeSeconds.set(0);
            return;
        }
        Duration age = Duration.between(oldest, Instant.now());
        oldestPendingAgeSeconds.set(Math.max(0, age.getSeconds()));
    }
}
