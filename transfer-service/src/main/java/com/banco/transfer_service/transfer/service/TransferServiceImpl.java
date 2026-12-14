package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.client.AccountServiceClient;
import com.banco.transfer_service.client.dto.AccountSummary;
import com.banco.transfer_service.correlation.CorrelationContext;
import com.banco.transfer_service.idempotency.IdempotencyService;
import com.banco.transfer_service.idempotency.IdempotencyService.Replay;
import com.banco.transfer_service.metrics.TransferMetrics;
import com.banco.transfer_service.outbox.OutboxService;
import com.banco.transfer_service.outbox.event.TransferInitiatedEvent;
import com.banco.transfer_service.security.CustomerContext;
import com.banco.transfer_service.transfer.domain.Money;
import com.banco.transfer_service.transfer.domain.Transfer;
import com.banco.transfer_service.transfer.dto.CreateTransferRequest;
import com.banco.transfer_service.transfer.dto.TransferResponse;
import com.banco.transfer_service.transfer.exception.TransferNotFoundException;
import com.banco.transfer_service.transfer.exception.TransferValidationException;
import com.banco.transfer_service.transfer.dto.PageResponse;
import com.banco.transfer_service.transfer.mapper.TransferMapper;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransferServiceImpl implements TransferService {

    private final TransferRepository repository;
    private final TransferMapper mapper;
    private final IdempotencyService idempotencyService;
    private final AccountServiceClient accountServiceClient;
    private final OutboxService outboxService;
    private final ObjectMapper objectMapper;
    private final TransferMetrics metrics;
    private final TransactionTemplate transactionTemplate;

    @Override
    public TransferResponse create(
            CreateTransferRequest request,
            CustomerContext customer,
            String idempotencyKey
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header is required");
        }

        Money money = Money.of(request.amount(), request.currency());

        if (request.sourceAccountId().equals(request.targetAccountId())) {
            throw TransferValidationException.sameAccount(request.sourceAccountId());
        }

        String requestHash = hash(customer.customerId(), request, money);

        // Replay rapido: si la clave ya termino, no se llama a account-service.
        Optional<Replay> early = idempotencyService.findReplay(
                customer.customerId(), idempotencyKey, requestHash
        );
        if (early.isPresent()) {
            return replay(early.get(), customer.customerId(), idempotencyKey);
        }

        // Las llamadas remotas quedan fuera de toda transaccion de base de
        // datos para no retener una conexion mientras account-service responde.
        AccountSummary source = accountServiceClient.getAccountSummary(
                request.sourceAccountId()
        );
        validateSourceOwnership(source, customer);
        validateAccount("Source", source.id(), source.currency(), source.status(), money);

        AccountSummary target = accountServiceClient.getAccountSummary(
                request.targetAccountId()
        );
        validateAccount("Target", target.id(), target.currency(), target.status(), money);

        // Transaccion corta: reservar la clave, insertar la transferencia y el
        // evento de outbox, y enlazar la clave con la transferencia.
        CreateOutcome outcome = transactionTemplate.execute(status ->
                createInTransaction(customer, request, money, idempotencyKey, requestHash)
        );
        if (outcome == null) {
            throw new IllegalStateException("Transfer creation transaction returned null");
        }

        if (outcome.created()) {
            metrics.created();
        }
        if (outcome.needsCompletion()) {
            completeQuietly(customer.customerId(), idempotencyKey, outcome.response());
        }

        return outcome.response();
    }

    @Override
    @Transactional(readOnly = true)
    public TransferResponse getById(UUID id, CustomerContext customer) {
        Transfer transfer = customer.admin()
                ? repository.findById(id).orElseThrow(() -> new TransferNotFoundException(id))
                : repository.findByIdAndCustomerId(id, customer.customerId())
                        .orElseThrow(() -> new TransferNotFoundException(id));

        return mapper.toResponse(transfer);
    }

    private static final int DEFAULT_PAGE = 0;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    @Override
    @Transactional(readOnly = true)
    public PageResponse<TransferResponse> list(CustomerContext customer, int page, int size) {
        int safePage = Math.max(page, DEFAULT_PAGE);
        int safeSize = size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        PageRequest pageable = PageRequest.of(
                safePage,
                safeSize,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        );

        Page<TransferResponse> transfers = (customer.admin()
                ? repository.findAllBy(pageable)
                : repository.findAllByCustomerId(customer.customerId(), pageable))
                .map(mapper::toResponse);

        return new PageResponse<>(
                transfers.getContent(),
                transfers.getNumber(),
                transfers.getSize(),
                transfers.getTotalElements(),
                transfers.getTotalPages()
        );
    }

    private CreateOutcome createInTransaction(
            CustomerContext customer,
            CreateTransferRequest request,
            Money money,
            String idempotencyKey,
            String requestHash
    ) {
        Optional<Replay> existing = idempotencyService.reserve(
                customer.customerId(), idempotencyKey, requestHash
        );
        if (existing.isPresent()) {
            return outcomeForReplay(existing.get(), customer.customerId());
        }

        Transfer transfer = Transfer.initiate(
                customer.customerId(),
                request.sourceAccountId(),
                request.targetAccountId(),
                money,
                request.reference(),
                CorrelationContext.getOrGenerate()
        );

        Transfer saved = repository.saveAndFlush(transfer);

        outboxService.record(new TransferInitiatedEvent(
                UUID.randomUUID(),
                saved.getId(),
                saved.getCustomerId(),
                saved.getSourceAccountId(),
                saved.getTargetAccountId(),
                saved.getAmount().getAmount(),
                saved.getAmount().getCurrency(),
                saved.getReference(),
                Instant.now(),
                saved.getCorrelationId()
        ));

        idempotencyService.attach(customer.customerId(), idempotencyKey, saved.getId());

        return new CreateOutcome(mapper.toResponse(saved), true, true);
    }

    private CreateOutcome outcomeForReplay(Replay replay, UUID customerId) {
        if (replay.completed()) {
            return new CreateOutcome(deserialize(replay.response().body()), false, false);
        }

        Transfer transfer = findTransfer(replay.transferId(), customerId);
        return new CreateOutcome(mapper.toResponse(transfer), true, false);
    }

    private TransferResponse replay(Replay replay, UUID customerId, String key) {
        if (replay.completed()) {
            return deserialize(replay.response().body());
        }

        TransferResponse response = mapper.toResponse(
                findTransfer(replay.transferId(), customerId)
        );
        completeQuietly(customerId, key, response);
        return response;
    }

    private Transfer findTransfer(UUID transferId, UUID customerId) {
        return repository.findByIdAndCustomerId(transferId, customerId)
                .orElseThrow(() -> new IllegalStateException(
                        "Idempotent transfer not found: " + transferId
                ));
    }

    private void completeQuietly(UUID customerId, String key, TransferResponse response) {
        try {
            idempotencyService.complete(customerId, key, 201, serialize(response));
        } catch (RuntimeException ex) {
            // La transferencia ya esta commiteada. Si el complete falla, el
            // reintento con la misma clave reconstruye la respuesta desde
            // transfer_id y vuelve a intentar guardarla.
            log.warn(
                    "Transfer {} was committed but its idempotency response could not be "
                            + "stored; a retry with the same key will replay it",
                    response.id(),
                    ex
            );
        }
    }

    private void validateSourceOwnership(AccountSummary source, CustomerContext customer) {
        if (!customer.admin() && !customer.customerId().equals(source.customerId())) {
            // Do not reveal whether the account exists but belongs to someone else.
            throw TransferValidationException.sourceAccountNotFound(source.id());
        }
    }

    private void validateAccount(
            String role,
            UUID accountId,
            String currency,
            String status,
            Money money
    ) {
        if (!"ACTIVE".equalsIgnoreCase(status)) {
            throw TransferValidationException.accountNotActive(role, accountId, status);
        }
        if (currency == null || !currency.equalsIgnoreCase(money.getCurrency())) {
            throw TransferValidationException.currencyMismatch(
                    role, accountId, currency, money.getCurrency()
            );
        }
    }

    private String hash(UUID customerId, CreateTransferRequest request, Money money) {
        String payload = customerId + "|"
                + request.sourceAccountId() + "|"
                + request.targetAccountId() + "|"
                + money.getAmount().stripTrailingZeros().toPlainString() + "|"
                + money.getCurrency() + "|"
                + request.reference();

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private TransferResponse deserialize(String body) {
        try {
            return objectMapper.readValue(body, TransferResponse.class);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Stored idempotent response is unreadable", ex);
        }
    }

    private String serialize(TransferResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Could not store idempotent response", ex);
        }
    }

    private record CreateOutcome(
            TransferResponse response,
            boolean needsCompletion,
            boolean created
    ) {
    }
}
