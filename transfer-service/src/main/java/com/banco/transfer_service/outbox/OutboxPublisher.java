package com.banco.transfer_service.outbox;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "outbox.publisher.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {

    private static final Duration SEND_TIMEOUT = Duration.ofSeconds(5);

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final OutboxMetrics metrics;
    private final PlatformTransactionManager transactionManager;

    private final String owner = UUID.randomUUID().toString();

    @Value("${outbox.topic}")
    private String topic;

    @Value("${outbox.batch-size}")
    private int batchSize;

    @Value("${outbox.max-attempts}")
    private int maxAttempts;

    @Value("${outbox.retry-backoff}")
    private Duration retryBackoff;

    @Value("${outbox.claim-timeout:30s}")
    private Duration claimTimeout;

    private TransactionTemplate transactionTemplate;

    private TransactionTemplate transactionTemplate() {
        if (transactionTemplate == null) {
            transactionTemplate = new TransactionTemplate(transactionManager);
        }
        return transactionTemplate;
    }

    /**
     * Reclama un lote en una transaccion corta y publica a Kafka fuera de ella.
     * El estado (publicado, reintento o DLQ) se persiste en otra transaccion por
     * evento, de modo que una instancia no retiene locks mientras Kafka responde.
     */
    @Scheduled(fixedDelayString = "${outbox.poll-interval:500ms}")
    public void publishPending() {
        for (OutboxEvent event : claimBatch()) {
            publish(event);
        }
    }

    private List<OutboxEvent> claimBatch() {
        Instant now = Instant.now();
        Instant claimedUntil = now.plus(claimTimeout);
        try {
            List<OutboxEvent> claimed = transactionTemplate().execute(status -> {
                List<OutboxEvent> events = repository.claimPending(now, batchSize);
                for (OutboxEvent event : events) {
                    event.claim(owner, claimedUntil);
                }
                repository.saveAll(events);
                return events;
            });
            return claimed == null ? List.of() : claimed;
        } catch (Exception ex) {
            log.error("Could not claim outbox events", ex);
            return List.of();
        }
    }

    private void publish(OutboxEvent event) {
        try {
            Instant publishedAt = Instant.now();
            send(topic, event);
            markPublished(event.getId(), publishedAt);
            metrics.published(Duration.between(event.getOccurredAt(), publishedAt));
        } catch (Exception ex) {
            handleFailure(event, ex);
        }
    }

    private void markPublished(UUID id, Instant publishedAt) {
        transactionTemplate().executeWithoutResult(status -> repository.findById(id).ifPresent(fresh -> {
            if (fresh.getPublishedAt() == null && fresh.getDeadLetteredAt() == null) {
                fresh.markPublished(publishedAt);
                repository.save(fresh);
            }
        }));
    }

    private void send(String targetTopic, OutboxEvent event) throws Exception {
        CompletableFuture<SendResult<String, String>> future =
                kafkaTemplate.send(targetTopic, event.getAggregateId().toString(), event.getPayload());
        future.get(SEND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void handleFailure(OutboxEvent event, Exception ex) {
        int attempted = event.getAttempts() + 1;
        Instant now = Instant.now();
        if (attempted >= maxAttempts) {
            try {
                send(topic + ".dlq", event);
                markDeadLettered(event.getId(), now);
                metrics.deadLettered();
                log.warn("Evento {} enviado a la cola de fallos tras {} intentos", event.getId(), attempted, ex);
            } catch (Exception dlqError) {
                markFailed(event.getId(), now.plus(retryBackoff.multipliedBy(attempted)));
                log.error("No se pudo enviar el evento {} a la cola de fallos", event.getId(), dlqError);
            }
            return;
        }
        markFailed(event.getId(), now.plus(retryBackoff.multipliedBy(attempted)));
        metrics.retried();
        log.warn("Publicacion de {} fallida (intento {}). Reintentando en {}",
                event.getId(), attempted, retryBackoff.multipliedBy(attempted), ex);
    }

    private void markDeadLettered(UUID id, Instant at) {
        transactionTemplate().executeWithoutResult(status -> repository.findById(id).ifPresent(fresh -> {
            if (fresh.getPublishedAt() == null && fresh.getDeadLetteredAt() == null) {
                fresh.markDeadLettered(at);
                repository.save(fresh);
            }
        }));
    }

    private void markFailed(UUID id, Instant nextAttempt) {
        transactionTemplate().executeWithoutResult(status -> repository.findById(id).ifPresent(fresh -> {
            if (fresh.getPublishedAt() == null && fresh.getDeadLetteredAt() == null) {
                fresh.markFailed(nextAttempt);
                repository.save(fresh);
            }
        }));
    }
}
