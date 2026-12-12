package com.banco.transfer_service.outbox;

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
        name = "outbox.retention.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class OutboxRetentionJob {

    private final OutboxEventRepository repository;
    private final OutboxMetrics metrics;

    @Value("${outbox.retention.published:7d}")
    private Duration publishedRetention;

    @Value("${outbox.retention.dlq:30d}")
    private Duration dlqRetention;

    @Value("${outbox.retention.batch-size:500}")
    private int batchSize;

    /**
     * Purga en lotes para que una acumulacion grande no bloquee una unica
     * transaccion larga. Cada llamada al repositorio borra como maximo
     * batch-size filas y se repite mientras queden candidatos.
     */
    @Scheduled(fixedDelayString = "${outbox.retention.purge-interval:1h}")
    public void purge() {
        Instant now = Instant.now();
        Instant publishedBefore = now.minus(publishedRetention);
        Instant deadLetteredBefore = now.minus(dlqRetention);
        try {
            int total = 0;
            int deleted;
            do {
                deleted = repository.purge(publishedBefore, deadLetteredBefore, batchSize);
                total += deleted;
            } while (deleted == batchSize);
            metrics.purged(total);
            if (total > 0) {
                log.info("Retencion del outbox elimino {} eventos", total);
            }
        } catch (Exception ex) {
            log.error("No se pudo purgar el outbox", ex);
        }
    }
}
