package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.client.AccountServiceClient;
import com.banco.transfer_service.client.AccountServiceException;
import com.banco.transfer_service.client.dto.AccountSummary;
import com.banco.transfer_service.correlation.CorrelationContext;
import com.banco.transfer_service.idempotency.IdempotencyService;
import com.banco.transfer_service.idempotency.IdempotencyService.Replay;
import com.banco.transfer_service.idempotency.exception.IdempotencyKeyReusedException;
import com.banco.transfer_service.metrics.TransferMetrics;
import com.banco.transfer_service.outbox.DomainEvent;
import com.banco.transfer_service.outbox.OutboxService;
import com.banco.transfer_service.outbox.event.TransferInitiatedEvent;
import com.banco.transfer_service.security.CustomerContext;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.domain.TransferStatus;
import com.banco.transfer_service.transfer.dto.CreateTransferRequest;
import com.banco.transfer_service.transfer.dto.TransferResponse;
import com.banco.transfer_service.transfer.exception.TransferNotFoundException;
import com.banco.transfer_service.transfer.exception.TransferValidationException;
import com.banco.transfer_service.transfer.mapper.TransferMapper;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TransferServiceImplTest {

    private static final UUID CUSTOMER_ID = UUID.randomUUID();
    private static final UUID OTHER_CUSTOMER_ID = UUID.randomUUID();
    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final UUID TRANSFER_ID = UUID.randomUUID();
    private static final String KEY = "idem-transfer";

    @Mock
    private TransferRepository repository;

    @Mock
    private TransferMapper mapper;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private AccountServiceClient accountServiceClient;

    @Mock
    private OutboxService outboxService;

    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private TransferMetrics metrics;

    private TransferServiceImpl transferService;

    private final CustomerContext customer = new CustomerContext(CUSTOMER_ID, false);

    @BeforeEach
    void setUp() {
        TransactionTemplate transactionTemplate = new TransactionTemplate();
        transactionTemplate.setTransactionManager(new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        });

        transferService = new TransferServiceImpl(
                repository,
                mapper,
                idempotencyService,
                accountServiceClient,
                outboxService,
                objectMapper,
                metrics,
                transactionTemplate
        );
    }

    @AfterEach
    void tearDown() {
        CorrelationContext.clear();
    }

    @Test
    void create_persistsTransferRecordsOutboxAndCompletesIdempotency() throws Exception {
        CorrelationContext.set("corr-create");
        stubClient();
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(idempotencyService.reserve(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> {
            Transfer transfer = invocation.getArgument(0);
            ReflectionTestUtils.setField(transfer, "id", TRANSFER_ID);
            return transfer;
        });
        TransferResponse response = response(TRANSFER_ID);
        when(mapper.toResponse(any(Transfer.class))).thenReturn(response);
        when(objectMapper.writeValueAsString(response)).thenReturn("stored-body");

        TransferResponse result = transferService.create(request(), customer, KEY);

        assertThat(result).isEqualTo(response);
        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outboxService).record(event.capture());
        assertThat(event.getValue()).isInstanceOf(TransferInitiatedEvent.class);
        TransferInitiatedEvent initiated = (TransferInitiatedEvent) event.getValue();
        assertThat(initiated.transferId()).isEqualTo(TRANSFER_ID);
        assertThat(initiated.customerId()).isEqualTo(CUSTOMER_ID);
        assertThat(initiated.sourceAccountId()).isEqualTo(SOURCE);
        assertThat(initiated.targetAccountId()).isEqualTo(TARGET);
        assertThat(initiated.amount()).isEqualByComparingTo("25.00");
        assertThat(initiated.currency()).isEqualTo("EUR");
        assertThat(initiated.eventType()).isEqualTo("TransferInitiated");
        assertThat(initiated.correlationId()).isEqualTo("corr-create");

        verify(idempotencyService).attach(CUSTOMER_ID, KEY, TRANSFER_ID);
        verify(idempotencyService).complete(CUSTOMER_ID, KEY, 201, "stored-body");
        verify(metrics).created();
    }

    @Test
    void create_whenKeyWasCompleted_replaysStoredResponse() throws Exception {
        TransferResponse stored = response(TRANSFER_ID);
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.of(new Replay(
                        new IdempotencyService.StoredResponse(201, "stored-body"), null
                )));
        when(objectMapper.readValue("stored-body", TransferResponse.class)).thenReturn(stored);

        TransferResponse result = transferService.create(request(), customer, KEY);

        assertThat(result).isEqualTo(stored);
        verifyNoInteractions(accountServiceClient);
        verify(repository, never()).saveAndFlush(any(Transfer.class));
        verify(outboxService, never()).record(any(DomainEvent.class));
        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(idempotencyService, never())
                .complete(any(UUID.class), anyString(), anyInt(), anyString());
        verify(metrics, never()).created();
    }

    @Test
    void create_whenInProgressButTransferWasCommitted_recoversWithoutRemoteCalls() throws Exception {
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.of(new Replay(null, TRANSFER_ID)));
        Transfer transfer = transfer();
        TransferResponse stored = response(TRANSFER_ID);
        when(repository.findByIdAndCustomerId(TRANSFER_ID, CUSTOMER_ID))
                .thenReturn(Optional.of(transfer));
        when(mapper.toResponse(transfer)).thenReturn(stored);
        when(objectMapper.writeValueAsString(stored)).thenReturn("recovered-body");

        TransferResponse result = transferService.create(request(), customer, KEY);

        assertThat(result).isEqualTo(stored);
        verifyNoInteractions(accountServiceClient);
        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(idempotencyService).complete(CUSTOMER_ID, KEY, 201, "recovered-body");
        verify(metrics, never()).created();
    }

    @Test
    void create_whenReserveFindsCompletedReplay_returnsStoredWithoutDuplicate() throws Exception {
        stubClient();
        TransferResponse stored = response(TRANSFER_ID);
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(idempotencyService.reserve(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.of(new Replay(
                        new IdempotencyService.StoredResponse(201, "stored-body"), null
                )));
        when(objectMapper.readValue("stored-body", TransferResponse.class)).thenReturn(stored);

        TransferResponse result = transferService.create(request(), customer, KEY);

        assertThat(result).isEqualTo(stored);
        verify(repository, never()).saveAndFlush(any(Transfer.class));
        verify(outboxService, never()).record(any(DomainEvent.class));
        verify(idempotencyService, never())
                .attach(any(UUID.class), anyString(), any(UUID.class));
        verify(idempotencyService, never())
                .complete(any(UUID.class), anyString(), anyInt(), anyString());
        verify(metrics, never()).created();
    }

    @Test
    void create_whenReserveFindsCommittedTransferInRace_recoversAndCompletes() throws Exception {
        stubClient();
        Transfer transfer = transfer();
        TransferResponse stored = response(TRANSFER_ID);
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(idempotencyService.reserve(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.of(new Replay(null, TRANSFER_ID)));
        when(repository.findByIdAndCustomerId(TRANSFER_ID, CUSTOMER_ID))
                .thenReturn(Optional.of(transfer));
        when(mapper.toResponse(transfer)).thenReturn(stored);
        when(objectMapper.writeValueAsString(stored)).thenReturn("recovered-body");

        TransferResponse result = transferService.create(request(), customer, KEY);

        assertThat(result).isEqualTo(stored);
        verify(repository, never()).saveAndFlush(any(Transfer.class));
        verify(idempotencyService).complete(CUSTOMER_ID, KEY, 201, "recovered-body");
        verify(metrics, never()).created();
    }

    @Test
    void create_callsAccountServiceOutsideTransactionAndReservesInside() {
        AtomicBoolean remoteInTransaction = new AtomicBoolean(true);
        AtomicBoolean reserveInTransaction = new AtomicBoolean(false);

        when(accountServiceClient.getAccountSummary(any(UUID.class))).thenAnswer(invocation -> {
            remoteInTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            UUID accountId = invocation.getArgument(0);
            return accountId.equals(SOURCE)
                    ? new AccountSummary(SOURCE, CUSTOMER_ID, "EUR", "ACTIVE")
                    : new AccountSummary(TARGET, OTHER_CUSTOMER_ID, "EUR", "ACTIVE");
        });
        when(idempotencyService.reserve(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenAnswer(invocation -> {
                    reserveInTransaction.set(
                            TransactionSynchronizationManager.isActualTransactionActive()
                    );
                    return Optional.empty();
                });
        when(repository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> {
            Transfer transfer = invocation.getArgument(0);
            ReflectionTestUtils.setField(transfer, "id", TRANSFER_ID);
            return transfer;
        });
        when(mapper.toResponse(any(Transfer.class))).thenReturn(response(TRANSFER_ID));
        when(objectMapper.writeValueAsString(any())).thenReturn("stored-body");

        transferService.create(request(), customer, KEY);

        assertThat(remoteInTransaction).isFalse();
        assertThat(reserveInTransaction).isTrue();
    }

    @Test
    void create_whenCompleteFails_stillReturnsCommittedTransfer() throws Exception {
        stubClient();
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(idempotencyService.reserve(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> {
            Transfer transfer = invocation.getArgument(0);
            ReflectionTestUtils.setField(transfer, "id", TRANSFER_ID);
            return transfer;
        });
        TransferResponse response = response(TRANSFER_ID);
        when(mapper.toResponse(any(Transfer.class))).thenReturn(response);
        when(objectMapper.writeValueAsString(response)).thenReturn("stored-body");
        doThrow(new IllegalStateException("database unavailable"))
                .when(idempotencyService).complete(CUSTOMER_ID, KEY, 201, "stored-body");

        TransferResponse result = transferService.create(request(), customer, KEY);

        assertThat(result).isEqualTo(response);
        verify(repository).saveAndFlush(any(Transfer.class));
        verify(metrics).created();
    }

    @Test
    void create_whenIdempotencyKeyWasReused_failsBeforeRemoteCalls() {
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenThrow(new IdempotencyKeyReusedException(KEY));

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(IdempotencyKeyReusedException.class)
                .hasMessageContaining("different request");

        verifyNoInteractions(accountServiceClient);
        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_withoutIdempotencyKey_throwsIllegalArgument() {
        assertThatThrownBy(() -> transferService.create(request(), customer, " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Idempotency-Key header is required");

        verifyNoInteractions(accountServiceClient);
        verifyNoInteractions(idempotencyService);
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_whenSourceAccountLookupFails_propagatesAccountServiceError() {
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(accountServiceClient.getAccountSummary(SOURCE)).thenThrow(
                new AccountServiceException(
                        HttpStatus.NOT_FOUND, SOURCE, "Not Found", "{\"detail\":\"missing\"}"
                )
        );

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(AccountServiceException.class)
                .hasMessageContaining("404");

        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_whenSourceBelongsToAnotherCustomer_rejectsWithoutReservingKey() {
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(accountServiceClient.getAccountSummary(SOURCE)).thenReturn(
                new AccountSummary(SOURCE, OTHER_CUSTOMER_ID, "EUR", "ACTIVE")
        );

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(TransferValidationException.class)
                .hasMessageContaining("was not found for this customer");

        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_asAdmin_canTransferFromAnotherCustomersAccount() {
        CustomerContext admin = new CustomerContext(CUSTOMER_ID, true);
        when(accountServiceClient.getAccountSummary(SOURCE)).thenReturn(
                new AccountSummary(SOURCE, OTHER_CUSTOMER_ID, "EUR", "ACTIVE")
        );
        when(accountServiceClient.getAccountSummary(TARGET)).thenReturn(
                new AccountSummary(TARGET, OTHER_CUSTOMER_ID, "EUR", "ACTIVE")
        );
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(idempotencyService.reserve(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(Transfer.class))).thenAnswer(invocation -> {
            Transfer transfer = invocation.getArgument(0);
            ReflectionTestUtils.setField(transfer, "id", TRANSFER_ID);
            return transfer;
        });
        when(mapper.toResponse(any(Transfer.class))).thenReturn(response(TRANSFER_ID));
        when(objectMapper.writeValueAsString(any())).thenReturn("stored-body");

        TransferResponse result = transferService.create(request(), admin, KEY);

        assertThat(result.id()).isEqualTo(TRANSFER_ID);
        verify(idempotencyService).reserve(eq(CUSTOMER_ID), eq(KEY), anyString());
    }

    @Test
    void create_whenSourceAndTargetAreTheSame_rejectsWithoutRemoteCalls() {
        assertThatThrownBy(() -> transferService.create(request(SOURCE), customer, KEY))
                .isInstanceOf(TransferValidationException.class)
                .hasMessageContaining("must be different");

        verifyNoInteractions(accountServiceClient);
        verifyNoInteractions(idempotencyService);
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_whenSourceIsNotActive_rejectsBeforeReservingIdempotencyKey() {
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(accountServiceClient.getAccountSummary(SOURCE)).thenReturn(
                new AccountSummary(SOURCE, CUSTOMER_ID, "EUR", "BLOCKED")
        );

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(TransferValidationException.class)
                .hasMessageContaining("Source account")
                .hasMessageContaining("BLOCKED");

        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_whenSourceCurrencyDiffers_rejectsBeforeReservingIdempotencyKey() {
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(accountServiceClient.getAccountSummary(SOURCE)).thenReturn(
                new AccountSummary(SOURCE, CUSTOMER_ID, "USD", "ACTIVE")
        );

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(TransferValidationException.class)
                .hasMessageContaining("Source account")
                .hasMessageContaining("USD")
                .hasMessageContaining("EUR");

        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_whenTargetIsNotActive_rejectsBeforeReservingIdempotencyKey() {
        stubSource();
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(accountServiceClient.getAccountSummary(TARGET)).thenReturn(
                new AccountSummary(TARGET, OTHER_CUSTOMER_ID, "EUR", "CLOSED")
        );

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(TransferValidationException.class)
                .hasMessageContaining("Target account")
                .hasMessageContaining("CLOSED");

        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void create_whenTargetCurrencyDiffers_rejectsBeforeReservingIdempotencyKey() {
        stubSource();
        when(idempotencyService.findReplay(eq(CUSTOMER_ID), eq(KEY), anyString()))
                .thenReturn(Optional.empty());
        when(accountServiceClient.getAccountSummary(TARGET)).thenReturn(
                new AccountSummary(TARGET, OTHER_CUSTOMER_ID, "USD", "ACTIVE")
        );

        assertThatThrownBy(() -> transferService.create(request(), customer, KEY))
                .isInstanceOf(TransferValidationException.class)
                .hasMessageContaining("Target account")
                .hasMessageContaining("USD")
                .hasMessageContaining("EUR");

        verify(idempotencyService, never()).reserve(any(UUID.class), anyString(), anyString());
        verify(repository, never()).saveAndFlush(any(Transfer.class));
    }

    @Test
    void getById_asOwner_usesScopedLookup() {
        Transfer transfer = transfer();
        when(repository.findByIdAndCustomerId(TRANSFER_ID, CUSTOMER_ID))
                .thenReturn(Optional.of(transfer));
        when(mapper.toResponse(transfer)).thenReturn(response(TRANSFER_ID));

        assertThat(transferService.getById(TRANSFER_ID, customer).id()).isEqualTo(TRANSFER_ID);

        verify(repository).findByIdAndCustomerId(TRANSFER_ID, CUSTOMER_ID);
        verify(repository, never()).findById(any(UUID.class));
    }

    @Test
    void getById_asAdmin_usesUnscopedLookup() {
        Transfer transfer = transfer();
        when(repository.findById(TRANSFER_ID)).thenReturn(Optional.of(transfer));
        when(mapper.toResponse(transfer)).thenReturn(response(TRANSFER_ID));

        transferService.getById(TRANSFER_ID, new CustomerContext(CUSTOMER_ID, true));

        verify(repository).findById(TRANSFER_ID);
        verify(repository, never()).findByIdAndCustomerId(any(UUID.class), any(UUID.class));
    }

    @Test
    void getById_whenMissing_throwsTransferNotFound() {
        when(repository.findByIdAndCustomerId(TRANSFER_ID, CUSTOMER_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> transferService.getById(TRANSFER_ID, customer))
                .isInstanceOf(TransferNotFoundException.class)
                .hasMessageContaining(TRANSFER_ID.toString());
    }

    @Test
    void list_asOwner_returnsOnlyCustomerTransfers() {
        Transfer transfer = transfer();
        when(repository.findAllByCustomerId(eq(CUSTOMER_ID), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(transfer), PageRequest.of(0, 20), 1));
        when(mapper.toResponse(transfer)).thenReturn(response(TRANSFER_ID));

        var result = transferService.list(customer, 0, 20);

        assertThat(result.items()).hasSize(1);
        assertThat(result.totalItems()).isEqualTo(1);
        verify(repository).findAllByCustomerId(eq(CUSTOMER_ID), argThat(pageable ->
                pageable.getPageNumber() == 0
                        && pageable.getPageSize() == 20
                        && pageable.getSort().getOrderFor("createdAt") != null
                        && pageable.getSort().getOrderFor("createdAt").isDescending()
        ));
        verify(repository, never()).findAllBy(any(Pageable.class));
    }

    @Test
    void list_asAdmin_returnsAllTransfersAndClampsSize() {
        when(repository.findAllBy(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 100), 0));

        transferService.list(new CustomerContext(CUSTOMER_ID, true), -1, 500);

        verify(repository).findAllBy(argThat(pageable ->
                pageable.getPageNumber() == 0 && pageable.getPageSize() == 100
        ));
        verify(repository, never()).findAllByCustomerId(any(UUID.class), any(Pageable.class));
    }
    private void stubClient() {
        stubSource();
        when(accountServiceClient.getAccountSummary(TARGET)).thenReturn(
                new AccountSummary(TARGET, OTHER_CUSTOMER_ID, "EUR", "ACTIVE")
        );
    }

    private void stubSource() {
        when(accountServiceClient.getAccountSummary(SOURCE)).thenReturn(
                new AccountSummary(SOURCE, CUSTOMER_ID, "EUR", "ACTIVE")
        );
    }

    private CreateTransferRequest request() {
        return request(TARGET);
    }

    private CreateTransferRequest request(UUID targetAccountId) {
        return new CreateTransferRequest(
                SOURCE, targetAccountId, new BigDecimal("25.00"), "EUR", "TRX-1"
        );
    }

    private Transfer transfer() {
        Transfer transfer = Transfer.initiate(
                CUSTOMER_ID, SOURCE, TARGET,
                Money.of(new BigDecimal("25.00"), "EUR"), "TRX-1", "corr-create"
        );
        ReflectionTestUtils.setField(transfer, "id", TRANSFER_ID);
        return transfer;
    }

    private TransferResponse response(UUID id) {
        return new TransferResponse(
                id, CUSTOMER_ID, SOURCE, TARGET, new BigDecimal("25.00"), "EUR",
                TransferStatus.PENDING, "TRX-1", Instant.now()
        );
    }
}




