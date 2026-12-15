package com.banco.transfer_service.idempotency;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        name = "idempotency.retention.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class IdempotencyRetentionJob {

    private final IdempotencyKeyRepository repository;
    private final IdempotencyMetrics metrics;

    @Value("${idempotency.retention.ttl:7d}")
    private Duration ttl;

    @Value("${idempotency.retention.batch-size:500}")
    private int batchSize;

    @Scheduled(fixedDelayString = "${idempotency.retention.purge-interval:1h}")
    public void purge() {
        Instant before = Instant.now().minus(ttl);
        try {
            int total = 0;
            int deleted;
            do {
                deleted = repository.purge(before, batchSize);
                total += deleted;
            } while (deleted == batchSize);
            metrics.purged(total);
            if (total > 0) {
                log.info("Retencion de idempotency keys elimino {} filas", total);
            }
        } catch (Exception ex) {
            log.error("No se pudo purgar idempotency keys", ex);
        }
    }
}
