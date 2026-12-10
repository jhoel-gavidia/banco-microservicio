package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.client.AccountServiceClient;
import com.banco.transfer_service.client.dto.AccountSummary;
import com.banco.transfer_service.correlation.CorrelationContext;
import com.banco.transfer_service.idempotency.IdempotencyService;
import com.banco.transfer_service.idempotency.IdempotencyService.StoredResponse;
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
import com.banco.transfer_service.transfer.mapper.TransferMapper;
import com.banco.transfer_service.transfer.repository.TransferRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TransferServiceImpl implements TransferService {

    private final TransferRepository repository;
    private final TransferMapper mapper;
    private final IdempotencyService idempotencyService;
    private final AccountServiceClient accountServiceClient;
    private final OutboxService outboxService;
    private final ObjectMapper objectMapper;
    private final TransferMetrics metrics;

    @Override
    @Transactional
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

        AccountSummary source = accountServiceClient.getAccountSummary(
                request.sourceAccountId()
        );
        validateSourceOwnership(source, customer);
        validateAccount("Source", source.id(), source.currency(), source.status(), money);

        AccountSummary target = accountServiceClient.getAccountSummary(
                request.targetAccountId()
        );
        validateAccount("Target", target.id(), target.currency(), target.status(), money);

        String requestHash = hash(customer.customerId(), request, money);

        Optional<StoredResponse> replay = idempotencyService.begin(
                customer.customerId(), idempotencyKey, requestHash
        );
        if (replay.isPresent()) {
            return deserialize(replay.get().body());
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

        TransferResponse response = mapper.toResponse(saved);

        idempotencyService.complete(
                customer.customerId(), idempotencyKey, 201, serialize(response)
        );

        metrics.created();
        return response;
    }

    @Override
    public TransferResponse getById(UUID id, CustomerContext customer) {
        Transfer transfer = customer.admin()
                ? repository.findById(id).orElseThrow(() -> new TransferNotFoundException(id))
                : repository.findByIdAndCustomerId(id, customer.customerId())
                        .orElseThrow(() -> new TransferNotFoundException(id));

        return mapper.toResponse(transfer);
    }

    @Override
    public List<TransferResponse> list(CustomerContext customer) {
        List<Transfer> transfers = customer.admin()
                ? repository.findAllByOrderByCreatedAtDesc()
                : repository.findAllByCustomerIdOrderByCreatedAtDesc(customer.customerId());

        return transfers.stream().map(mapper::toResponse).toList();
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
}
