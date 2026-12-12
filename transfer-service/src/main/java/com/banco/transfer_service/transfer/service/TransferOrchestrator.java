package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.client.AccountServiceClient;
import com.banco.transfer_service.client.AccountServiceException;
import com.banco.transfer_service.client.AccountServiceUnavailableException;
import com.banco.transfer_service.correlation.CorrelationContext;
import com.banco.transfer_service.metrics.TransferMetrics;
import com.banco.transfer_service.outbox.OutboxService;
import com.banco.transfer_service.outbox.event.TransferCompensatedEvent;
import com.banco.transfer_service.outbox.event.TransferCompletedEvent;
import com.banco.transfer_service.outbox.event.TransferDebitedEvent;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Component
@ConditionalOnProperty(
        name = "transfer.orchestrator.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class TransferOrchestrator {

    private static final List<TransferStatus> PROCESSABLE = List.of(
            TransferStatus.PENDING,
            TransferStatus.DEBITED,
            TransferStatus.COMPLETING,
            TransferStatus.COMPENSATING
    );

    private final TransferRepository repository;
    private final AccountServiceClient accountServiceClient;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;
    private final TransferMetrics metrics;
    private final ReentrantLock lock = new ReentrantLock();
    private final int batchSize;
    private final int maxAttempts;
    private final Duration retryBackoff;
    private final Duration maxBackoff;
    private final double jitterFactor;
    private final Duration circuitOpenBackoff;

    public TransferOrchestrator(
            TransferRepository repository,
            AccountServiceClient accountServiceClient,
            OutboxService outboxService,
            PlatformTransactionManager transactionManager,
            TransferMetrics metrics,
            @Value("${transfer.orchestrator.batch-size}") int batchSize,
            @Value("${transfer.orchestrator.max-attempts:5}") int maxAttempts,
            @Value("${transfer.orchestrator.retry-backoff}") Duration retryBackoff,
            @Value("${transfer.orchestrator.max-backoff:5m}") Duration maxBackoff,
            @Value("${transfer.orchestrator.jitter-factor:0.25}") double jitterFactor,
            @Value("${transfer.orchestrator.circuit-open-backoff}") Duration circuitOpenBackoff
    ) {
        this.repository = repository;
        this.accountServiceClient = accountServiceClient;
        this.outboxService = outboxService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.metrics = metrics;
        this.batchSize = batchSize;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.retryBackoff = retryBackoff;
        this.maxBackoff = maxBackoff;
        this.jitterFactor = Math.max(0, jitterFactor);
        this.circuitOpenBackoff = circuitOpenBackoff;
    }

    @Scheduled(fixedDelayString = "${transfer.orchestrator.poll-interval:500ms}")
    public void processPending() {
        if (!lock.tryLock()) {
            return;
        }
        try {
            List<UUID> ids = repository.findProcessableIds(
                    PROCESSABLE, Instant.now(), PageRequest.of(0, batchSize)
            );
            for (UUID id : ids) {
                process(id);
            }
        } catch (Exception ex) {
            log.error("Could not run transfer orchestrator", ex);
        } finally {
            lock.unlock();
        }
    }

    private void process(UUID id) {
        TransferData data = repository.findById(id).map(TransferData::from).orElse(null);
        if (data == null) {
            return;
        }

        if (data.correlationId() != null && !data.correlationId().isBlank()) {
            CorrelationContext.set(data.correlationId());
        }

        try {
            try {
                switch (data.status()) {
                    case PENDING -> debit(data);
                    case DEBITED, COMPLETING -> credit(data);
                    case COMPENSATING -> compensate(data);
                    default -> {
                    }
                }
            } catch (CallNotPermittedException ex) {
                handleFailure(
                        data, FailureKind.TRANSIENT, "circuit_open",
                        "account-service circuit is open", circuitOpenBackoff
                );
            } catch (BulkheadFullException ex) {
                handleFailure(
                        data, FailureKind.TRANSIENT, "bulkhead_full",
                        "account-service bulkhead is full", null
                );
            } catch (AccountServiceUnavailableException ex) {
                // Puede haber llegado a aplicarse (timeout/5xx) o no (conexion
                // rechazada); no se puede concluir, asi que nunca se compensa solo.
                handleFailure(data, FailureKind.AMBIGUOUS, "unavailable", ex.getMessage(), null);
            } catch (AccountServiceException ex) {
                FailureKind kind = classify(ex);
                handleFailure(data, kind, causeFor(ex, kind), ex.getMessage(), null);
            } catch (Exception ex) {
                log.error("Unexpected error processing transfer {}", id, ex);
                handleFailure(
                        data, FailureKind.AMBIGUOUS, "unexpected",
                        "unexpected error: " + ex.getMessage(), null
                );
            }
        } finally {
            CorrelationContext.clear();
        }
    }

    /**
     * 4xx definitivos (400/404/409/422) son fallos de negocio. 401/403/408/429 y
     * 5xx no permiten concluir si la operacion se aplico, asi que se tratan como
     * ambiguos y nunca disparan una compensacion automatica.
     */
    private static FailureKind classify(AccountServiceException ex) {
        int status = ex.getStatus().value();
        boolean nonConclusive = status >= 500
                || status == 401
                || status == 403
                || status == 408
                || status == 429;
        return nonConclusive ? FailureKind.AMBIGUOUS : FailureKind.BUSINESS;
    }

    private static String causeFor(AccountServiceException ex, FailureKind kind) {
        if (kind == FailureKind.BUSINESS) {
            return "business";
        }
        int status = ex.getStatus().value();
        return status == 401 || status == 403 ? "auth" : "server_error";
    }

    private void handleFailure(
            TransferData data,
            FailureKind kind,
            String cause,
            String reason,
            Duration floor
    ) {
        if (!PROCESSABLE.contains(data.status())) {
            return;
        }

        // Un rechazo de negocio es concluyente: no tiene sentido reintentar la
        // misma operacion. Se falla el debito o se pasa directo a compensar.
        if (kind == FailureKind.BUSINESS
                && data.status() != TransferStatus.COMPENSATING) {
            log.warn(
                    "Business failure processing transfer {} in {}: {}",
                    data.id(), data.status(), reason
            );
            if (data.status() == TransferStatus.PENDING) {
                applyFailed(data.id(), reason);
            } else {
                applyCompensating(data.id(), reason);
            }
            return;
        }

        int attempt = data.attempts() + 1;
        if (attempt >= maxAttempts) {
            handleExhausted(data, kind, cause, reason);
            return;
        }

        Instant nextAttempt = Instant.now().plus(nextBackoff(attempt, floor));
        metrics.clientRetry(cause);
        if (data.status() == TransferStatus.COMPENSATING) {
            metrics.compensationRetry(cause);
        }
        log.warn(
                "Failure processing transfer {} in {} ({}), retrying at {}: {}",
                data.id(), data.status(), cause, nextAttempt, reason
        );
        applyRetry(data.id(), nextAttempt, reason);
    }

    private void handleExhausted(
            TransferData data,
            FailureKind kind,
            String cause,
            String reason
    ) {
        switch (data.status()) {
            case PENDING -> {
                if (kind == FailureKind.TRANSIENT) {
                    log.error(
                            "Transfer {} exhausted {} attempts without debiting; marking FAILED",
                            data.id(), maxAttempts
                    );
                    applyFailed(data.id(), reason);
                } else {
                    applyManualReview(data.id(), reason, cause);
                }
            }
            case DEBITED, COMPLETING -> {
                if (kind == FailureKind.TRANSIENT) {
                    log.error(
                            "Transfer {} exhausted {} attempts crediting after a local rejection; compensating",
                            data.id(), maxAttempts
                    );
                    applyCompensating(data.id(), reason);
                } else {
                    applyManualReview(data.id(), reason, cause);
                }
            }
            case COMPENSATING -> applyManualReview(data.id(), reason, cause);
            default -> {
            }
        }
    }

    /**
     * Backoff exponencial con jitter y techo. El intento 1 espera la base, el 2
     * el doble, etc. El jitter evita que muchos reintentos despierten a la vez.
     */
    private Duration nextBackoff(int attempt, Duration floor) {
        double exponent = Math.min(attempt - 1, 20);
        long baseMillis = (long) (retryBackoff.toMillis() * Math.pow(2, exponent));
        long cappedMillis = Math.min(baseMillis, maxBackoff.toMillis());
        if (floor != null) {
            cappedMillis = Math.max(cappedMillis, floor.toMillis());
        }
        double jitter = 1.0;
        if (jitterFactor > 0) {
            jitter += ThreadLocalRandom.current().nextDouble(-jitterFactor, jitterFactor);
        }
        return Duration.ofMillis(Math.max(1L, (long) (cappedMillis * jitter)));
    }

    private void applyRetry(UUID id, Instant nextAttempt, String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(id).orElseThrow();
            transfer.scheduleRetry(nextAttempt, reason);
            repository.save(transfer);
        });
    }

    private void debit(TransferData data) {
        accountServiceClient.withdraw(
                data.sourceAccountId(),
                data.amount().getAmount(),
                data.amount().getCurrency(),
                data.reference(),
                technicalReference(data.id(), "DEBIT"),
                idempotencyKey(data.id(), "debit")
        );
        applyDebited(data);
    }

    private void credit(TransferData data) {
        accountServiceClient.deposit(
                data.targetAccountId(),
                data.amount().getAmount(),
                data.amount().getCurrency(),
                data.reference(),
                technicalReference(data.id(), "CREDIT"),
                idempotencyKey(data.id(), "credit")
        );
        applyCompleted(data);
    }

    private void compensate(TransferData data) {
        accountServiceClient.deposit(
                data.sourceAccountId(),
                data.amount().getAmount(),
                data.amount().getCurrency(),
                data.reference(),
                technicalReference(data.id(), "REFUND"),
                idempotencyKey(data.id(), "refund")
        );
        applyCompensated(data.id());
    }

    private void applyDebited(TransferData data) {
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(data.id()).orElseThrow();
            transfer.markDebited();
            outboxService.record(new TransferDebitedEvent(
                    UUID.randomUUID(),
                    transfer.getId(),
                    transfer.getCustomerId(),
                    transfer.getSourceAccountId(),
                    transfer.getAmount().getAmount(),
                    transfer.getAmount().getCurrency(),
                    Instant.now(),
                    transfer.getCorrelationId()
            ));
            repository.save(transfer);
        });
    }

    private void applyCompleted(TransferData data) {
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(data.id()).orElseThrow();
            if (transfer.getStatus() == TransferStatus.DEBITED) {
                transfer.markCompleting();
            }
            transfer.markCompleted();
            outboxService.record(new TransferCompletedEvent(
                    UUID.randomUUID(),
                    transfer.getId(),
                    transfer.getCustomerId(),
                    transfer.getSourceAccountId(),
                    transfer.getTargetAccountId(),
                    transfer.getAmount().getAmount(),
                    transfer.getAmount().getCurrency(),
                    Instant.now(),
                    transfer.getCorrelationId()
            ));
            repository.save(transfer);
            metrics.completed(transfer.getCreatedAt());
        });
    }

    private void applyCompensating(UUID id, String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(id).orElseThrow();
            transfer.markCompensating(reason);
            repository.save(transfer);
        });
    }

    private void applyCompensated(UUID id) {
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(id).orElseThrow();
            transfer.markCompensated();
            outboxService.record(new TransferCompensatedEvent(
                    UUID.randomUUID(),
                    transfer.getId(),
                    transfer.getCustomerId(),
                    transfer.getSourceAccountId(),
                    transfer.getAmount().getAmount(),
                    transfer.getAmount().getCurrency(),
                    transfer.getFailureReason(),
                    Instant.now(),
                    transfer.getCorrelationId()
            ));
            repository.save(transfer);
            metrics.compensated(transfer.getCreatedAt());
        });
    }

    private void applyFailed(UUID id, String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(id).orElseThrow();
            transfer.markFailed(reason);
            repository.save(transfer);
            metrics.failed(transfer.getCreatedAt());
        });
    }

    private void applyManualReview(UUID id, String reason, String cause) {
        log.error(
                "Transfer {} exhausted retries ({}); moving to MANUAL_REVIEW: {}",
                id, cause, reason
        );
        transactionTemplate.executeWithoutResult(status -> {
            Transfer transfer = repository.findById(id).orElseThrow();
            transfer.markManualReview(reason);
            repository.save(transfer);
            metrics.manualReview(cause);
        });
    }

    private static String idempotencyKey(UUID transferId, String operation) {
        return "transfer-" + transferId + "-" + operation;
    }

    /**
     * Referencia tecnica del asiento. No depende de la referencia del usuario,
     * asi que dos transferencias con la misma referencia no colisionan.
     */
    private static String technicalReference(UUID transferId, String operation) {
        return "TRF-" + transferId + "-" + operation;
    }

    private record TransferData(
            UUID id,
            UUID customerId,
            UUID sourceAccountId,
            UUID targetAccountId,
            Money amount,
            String reference,
            TransferStatus status,
            int attempts,
            String correlationId
    ) {
        static TransferData from(Transfer transfer) {
            return new TransferData(
                    transfer.getId(),
                    transfer.getCustomerId(),
                    transfer.getSourceAccountId(),
                    transfer.getTargetAccountId(),
                    transfer.getAmount(),
                    transfer.getReference(),
                    transfer.getStatus(),
                    transfer.getAttempts(),
                    transfer.getCorrelationId()
            );
        }
    }
}
