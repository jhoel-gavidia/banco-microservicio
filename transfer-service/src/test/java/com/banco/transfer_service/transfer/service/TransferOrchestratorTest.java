package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.client.AccountServiceClient;
import com.banco.transfer_service.client.AccountServiceException;
import com.banco.transfer_service.client.AccountServiceUnavailableException;
import com.banco.transfer_service.correlation.CorrelationContext;
import com.banco.transfer_service.metrics.TransferMetrics;
import com.banco.transfer_service.outbox.DomainEvent;
import com.banco.transfer_service.outbox.OutboxService;
import com.banco.transfer_service.outbox.event.TransferCompensatedEvent;
import com.banco.transfer_service.outbox.event.TransferCompletedEvent;
import com.banco.transfer_service.outbox.event.TransferDebitedEvent;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransferOrchestratorTest {

    private static final UUID TRANSFER_ID = UUID.randomUUID();
    private static final UUID CUSTOMER_ID = UUID.randomUUID();
    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final BigDecimal AMOUNT = new BigDecimal("25.00");
    private static final String CORRELATION = "corr-saga";

    private final TransferRepository repository = mock(TransferRepository.class);
    private final AccountServiceClient client = mock(AccountServiceClient.class);
    private final OutboxService outboxService = mock(OutboxService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final TransferMetrics metrics = mock(TransferMetrics.class);

    private TransferOrchestrator orchestrator;
    private String owner;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        when(repository.findClaimableIds(anyCollection(), any(Instant.class), anyInt()))
                .thenReturn(List.of(TRANSFER_ID));
        orchestrator = new TransferOrchestrator(
                repository, client, outboxService, transactionManager, metrics,
                10, 5, Duration.ofSeconds(2), Duration.ofMinutes(5), 0.0,
                Duration.ofSeconds(30), Duration.ofSeconds(30)
        );
        owner = (String) ReflectionTestUtils.getField(orchestrator, "owner");
    }

    @AfterEach
    void tearDown() {
        CorrelationContext.clear();
    }

    @Test
    void pendingTransfer_leasesHeldByAnotherWorker_areNotProcessed() {
        Transfer transfer = stubTransfer(TransferStatus.PENDING);
        ReflectionTestUtils.setField(transfer, "leaseOwner", "another-worker");

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.PENDING);
        verify(client, never()).withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString());
        verify(repository, never()).save(transfer);
    }

    @Test
    void pendingTransfer_debitsAndRecordsDebitedEvent() {
        Transfer transfer = stubTransfer(TransferStatus.PENDING);
        AtomicReference<String> correlationInClient = new AtomicReference<>();
        doAnswer(invocation -> {
            correlationInClient.set(CorrelationContext.current());
            return null;
        }).when(client).withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString());

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.DEBITED);
        verify(client).withdraw(
                SOURCE, AMOUNT, "EUR", "TRX-1",
                "TRF-" + TRANSFER_ID + "-DEBIT",
                "transfer-" + TRANSFER_ID + "-debit"
        );
        assertThat(correlationInClient.get()).isEqualTo(CORRELATION);
        assertThat(CorrelationContext.current()).isNull();

        DomainEvent event = capturedEvent();
        assertThat(event).isInstanceOf(TransferDebitedEvent.class);
        assertThat(event.eventType()).isEqualTo("TransferDebited");
        assertThat(event.correlationId()).isEqualTo(CORRELATION);
        verify(repository).save(transfer);
    }

    @Test
    void debitedTransfer_creditsAndRecordsCompletedEvent() {
        Transfer transfer = stubTransfer(TransferStatus.DEBITED);

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPLETED);
        verify(client).deposit(
                TARGET, AMOUNT, "EUR", "TRX-1",
                "TRF-" + TRANSFER_ID + "-CREDIT",
                "transfer-" + TRANSFER_ID + "-credit"
        );
        DomainEvent event = capturedEvent();
        assertThat(event).isInstanceOf(TransferCompletedEvent.class);
        assertThat(event.eventType()).isEqualTo("TransferCompleted");
        verify(metrics).completed(transfer.getCreatedAt());
    }

    @Test
    void pendingTransfer_withBusinessFailure_marksFailedWithoutOutbox() {
        Transfer transfer = stubTransfer(TransferStatus.PENDING);
        when(client.withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(businessFailure());

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.FAILED);
        assertThat(transfer.getFailureReason()).contains("422");
        verify(outboxService, never()).record(any(DomainEvent.class));
        verify(metrics).failed(transfer.getCreatedAt());
    }

    @Test
    void debitedTransfer_withBusinessFailure_marksCompensating() {
        Transfer transfer = stubTransfer(TransferStatus.DEBITED);
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(businessFailure());

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPENSATING);
        assertThat(transfer.getFailureReason()).contains("422");
        verify(outboxService, never()).record(any(DomainEvent.class));
    }

    @Test
    void compensatingTransfer_refundsSourceAndRecordsCompensatedEvent() {
        Transfer transfer = stubTransfer(TransferStatus.COMPENSATING);
        ReflectionTestUtils.setField(transfer, "failureReason", "credit failed");

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPENSATED);
        verify(client).deposit(
                SOURCE, AMOUNT, "EUR", "TRX-1",
                "TRF-" + TRANSFER_ID + "-REFUND",
                "transfer-" + TRANSFER_ID + "-refund"
        );
        DomainEvent event = capturedEvent();
        assertThat(event).isInstanceOf(TransferCompensatedEvent.class);
        assertThat(event.eventType()).isEqualTo("TransferCompensated");
        verify(metrics).compensated(transfer.getCreatedAt());
    }

    @Test
    void transientFailure_schedulesRetryWithoutChangingStatus() {
        Transfer transfer = stubTransfer(TransferStatus.PENDING);
        when(client.withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new AccountServiceUnavailableException("unreachable"));

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.PENDING);
        assertThat(transfer.getNextAttemptAt()).isNotNull().isAfter(Instant.now());
        assertThat(transfer.getFailureReason()).isEqualTo("unreachable");
        verify(outboxService, never()).record(any(DomainEvent.class));
        verify(metrics).clientRetry("unavailable");
    }

    @Test
    void circuitOpen_usesLongerBackoffAndRecordsRetryMetric() {
        CircuitBreaker circuitBreaker = mock(CircuitBreaker.class);
        when(circuitBreaker.getName()).thenReturn("accountService");
        when(circuitBreaker.getCircuitBreakerConfig()).thenReturn(CircuitBreakerConfig.ofDefaults());
        CallNotPermittedException circuitOpen =
                CallNotPermittedException.createCallNotPermittedException(circuitBreaker);
        stubTransfer(TransferStatus.PENDING);
        when(client.withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(circuitOpen);

        orchestrator.processPending();

        verify(metrics).clientRetry("circuit_open");
    }

    @Test
    void bulkheadFull_usesRetryBackoffAndRecordsRetryMetric() {
        ThreadPoolBulkhead bulkhead = mock(ThreadPoolBulkhead.class);
        when(bulkhead.getName()).thenReturn("accountService");
        when(bulkhead.getBulkheadConfig()).thenReturn(ThreadPoolBulkheadConfig.ofDefaults());
        BulkheadFullException bulkheadFull =
                BulkheadFullException.createBulkheadFullException(bulkhead);
        stubTransfer(TransferStatus.PENDING);
        when(client.withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(bulkheadFull);

        orchestrator.processPending();

        verify(metrics).clientRetry("bulkhead_full");
    }

    @Test
    void conflictOnCredit_compensatesImmediately() {
        Transfer transfer = stubTransfer(TransferStatus.DEBITED);
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(failure(HttpStatus.CONFLICT));

        orchestrator.processPending();

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPENSATING);
        verify(metrics, never()).manualReview(anyString());
    }

    @Test
    void ambiguousCreditFailure_isNeverCompensatedAndEndsInManualReview() {
        Transfer transfer = stubTransfer(TransferStatus.DEBITED);
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new AccountServiceUnavailableException("read timeout"));

        processTimes(5);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.MANUAL_REVIEW);
        verify(metrics).manualReview("unavailable");
        verify(client, never()).deposit(eq(SOURCE), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void authFailureOnPending_isNonConclusiveAndEndsInManualReview() {
        Transfer transfer = stubTransfer(TransferStatus.PENDING);
        when(client.withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(failure(HttpStatus.UNAUTHORIZED));

        processTimes(5);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.MANUAL_REVIEW);
        verify(metrics).manualReview("auth");
        verify(metrics, never()).failed(any(Instant.class));
    }

    @Test
    void localRejectionOnCredit_afterMaxAttemptsCompensates() {
        Transfer transfer = stubTransfer(TransferStatus.DEBITED);
        CallNotPermittedException circuitOpen = circuitOpen();
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(circuitOpen);

        processTimes(5);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPENSATING);
        verify(metrics, never()).manualReview(anyString());
    }

    @Test
    void localRejectionOnPending_afterMaxAttemptsFails() {
        Transfer transfer = stubTransfer(TransferStatus.PENDING);
        CallNotPermittedException circuitOpen = circuitOpen();
        when(client.withdraw(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(circuitOpen);

        processTimes(5);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.FAILED);
        verify(metrics).failed(transfer.getCreatedAt());
    }

    @Test
    void businessFailureDuringCompensation_retriesThenManualReview() {
        Transfer transfer = stubTransfer(TransferStatus.COMPENSATING);
        ReflectionTestUtils.setField(transfer, "failureReason", "credit failed");
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(failure(HttpStatus.CONFLICT));

        processTimes(5);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.MANUAL_REVIEW);
        verify(metrics, times(4)).compensationRetry("business");
        verify(metrics).manualReview("business");
    }

    @Test
    void serverErrorOnCredit_neverCompensates() {
        Transfer transfer = stubTransfer(TransferStatus.DEBITED);
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(failure(HttpStatus.SERVICE_UNAVAILABLE));

        processTimes(5);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.MANUAL_REVIEW);
        verify(metrics).manualReview("server_error");
        verify(metrics, never()).compensated(any(Instant.class));
    }

    @Test
    void compensationRetriesReuseStableRefundIdempotencyKey() {
        Transfer transfer = stubTransfer(TransferStatus.COMPENSATING);
        ReflectionTestUtils.setField(transfer, "failureReason", "credit failed");
        when(client.deposit(any(UUID.class), any(BigDecimal.class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new AccountServiceUnavailableException("read timeout"))
                .thenReturn(null);

        processTimes(2);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.COMPENSATED);
        verify(client, times(2)).deposit(
                SOURCE, AMOUNT, "EUR", "TRX-1",
                "TRF-" + TRANSFER_ID + "-REFUND",
                "transfer-" + TRANSFER_ID + "-refund"
        );
    }

    private void processTimes(int times) {
        for (int i = 0; i < times; i++) {
            orchestrator.processPending();
        }
    }

    private CallNotPermittedException circuitOpen() {
        CircuitBreaker circuitBreaker = mock(CircuitBreaker.class);
        when(circuitBreaker.getName()).thenReturn("accountService");
        when(circuitBreaker.getCircuitBreakerConfig()).thenReturn(CircuitBreakerConfig.ofDefaults());
        return CallNotPermittedException.createCallNotPermittedException(circuitBreaker);
    }

    private AccountServiceException failure(HttpStatus status) {
        return new AccountServiceException(status, SOURCE, status.getReasonPhrase(), "{}");
    }

    private Transfer stubTransfer(TransferStatus status) {
        Transfer transfer = Transfer.initiate(
                CUSTOMER_ID, SOURCE, TARGET,
                Money.of(AMOUNT, "EUR"), "TRX-1", CORRELATION
        );
        ReflectionTestUtils.setField(transfer, "id", TRANSFER_ID);
        ReflectionTestUtils.setField(transfer, "status", status);
        ReflectionTestUtils.setField(transfer, "leaseOwner", owner);
        ReflectionTestUtils.setField(transfer, "leaseUntil", Instant.now().plusSeconds(60));
        when(repository.findById(TRANSFER_ID)).thenReturn(Optional.of(transfer));
        return transfer;
    }

    private DomainEvent capturedEvent() {
        ArgumentCaptor<DomainEvent> captor = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outboxService).record(captor.capture());
        return captor.getValue();
    }

    private AccountServiceException businessFailure() {
        return new AccountServiceException(
                HttpStatus.UNPROCESSABLE_CONTENT, SOURCE, "Unprocessable Entity", "{}"
        );
    }
}
