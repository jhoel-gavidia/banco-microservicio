package com.banco.account_service.ledger.service;

import com.banco.account_service.account.Account;
import com.banco.account_service.account.CurrencyCode;
import com.banco.account_service.account.exception.AccountNotFoundException;
import com.banco.account_service.account.repository.AccountRepository;
import com.banco.account_service.correlation.CorrelationContext;
import com.banco.account_service.idempotency.IdempotencyService;
import com.banco.account_service.idempotency.IdempotencyService.StoredResponse;
import com.banco.account_service.metrics.AccountMetrics;
import com.banco.account_service.outbox.OutboxService;
import com.banco.account_service.outbox.event.AccountMovementEvent;
import com.banco.account_service.ledger.LedgerEntry;
import com.banco.account_service.ledger.LedgerEntryType;
import com.banco.account_service.ledger.dto.LedgerEntryResponse;
import com.banco.account_service.ledger.dto.PageResponse;
import com.banco.account_service.ledger.exception.CurrencyMismatchException;
import com.banco.account_service.ledger.exception.DuplicateReferenceException;
import com.banco.account_service.ledger.mapper.LedgerEntryMapper;
import com.banco.account_service.ledger.repository.LedgerEntryRepository;
import com.banco.account_service.security.CustomerContext;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LedgerServiceImpl implements LedgerService {

    private final AccountRepository accountRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final LedgerEntryMapper ledgerEntryMapper;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;
    private final OutboxService outboxService;
    private final AccountMetrics metrics;

    @Override
    @Transactional
    public LedgerEntryResponse deposit(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String reference,
            String technicalReference,
            String idempotencyKey,
            CustomerContext customer
    ) {
        return recordMovement(
                accountId, amount, currency, reference, technicalReference, LedgerEntryType.CREDIT,
                idempotencyKey, customer
        );
    }

    @Override
    @Transactional
    public LedgerEntryResponse withdraw(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String reference,
            String technicalReference,
            String idempotencyKey,
            CustomerContext customer
    ) {
        return recordMovement(
                accountId, amount, currency, reference, technicalReference, LedgerEntryType.DEBIT,
                idempotencyKey, customer
        );
    }

    private LedgerEntryResponse recordMovement(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String reference,
            String technicalReference,
            LedgerEntryType type,
            String idempotencyKey,
            CustomerContext customer
    ) {
        String ledgerReference = technicalReference == null || technicalReference.isBlank()
                ? reference
                : technicalReference;
        Account account = customer.admin() || customer.internal()
                ? accountRepository.findByIdForUpdate(accountId)
                        .orElseThrow(() -> new AccountNotFoundException(accountId))
                : accountRepository.findByIdForUpdateAndCustomerId(accountId, customer.customerId())
                        .orElseThrow(() -> new AccountNotFoundException(accountId));

        account.requireActive();

        String normalizedCurrency = normalizeCurrency(currency);
        if (normalizedCurrency != null
                && !normalizedCurrency.equals(account.getCurrency())) {
            throw new CurrencyMismatchException(
                    accountId, account.getCurrency(), normalizedCurrency
            );
        }

        boolean idempotent = idempotencyKey != null && !idempotencyKey.isBlank();

        if (idempotent) {
            // El hash se calcula sobre la referencia de usuario, no sobre la
            // tecnica: asi una clave guardada antes de introducir TRF-... sigue
            // reproduciendose sin un falso 409 durante el despliegue.
            Optional<StoredResponse> replay = idempotencyService.begin(
                    account.getCustomerId(), accountId, idempotencyKey,
                hash(accountId, type, amount, normalizedCurrency, reference)
            );
            if (replay.isPresent()) {
                return deserialize(replay.get().body());
            }
        }

        if (ledgerEntryRepository.existsByAccountIdAndReferenceAndType(
                accountId, ledgerReference, type
        )) {
            throw new DuplicateReferenceException(accountId, ledgerReference, type);
        }

        BigDecimal balanceAfter = type == LedgerEntryType.CREDIT
                ? account.credit(amount)
                : account.debit(amount);

        LedgerEntry entry = type == LedgerEntryType.CREDIT
                ? LedgerEntry.credit(account, amount, balanceAfter, ledgerReference, reference,
                        customer.actorId(), customer.actorType(), CorrelationContext.getOrGenerate(), customer.source())
                : LedgerEntry.debit(account, amount, balanceAfter, ledgerReference, reference,
                        customer.actorId(), customer.actorType(), CorrelationContext.getOrGenerate(), customer.source());

        LedgerEntryResponse response;
        try {
            LedgerEntry saved = ledgerEntryRepository.saveAndFlush(entry);
            outboxService.record("ACCOUNT", new AccountMovementEvent(
                    UUID.randomUUID(),
                    accountId,
                    account.getCustomerId(),
                    type,
                    amount,
                    balanceAfter,
                    reference,
                    ledgerReference,
                    saved.getCreatedAt(),
                    "ACCOUNT_MOVEMENT_RECORDED",
                    CorrelationContext.getOrGenerate()
            ));
            metrics.movement(type);
            response = ledgerEntryMapper.toResponse(saved);
        } catch (DataIntegrityViolationException ex) {
            if (isDuplicateReferenceViolation(ex)) {
                throw new DuplicateReferenceException(accountId, ledgerReference, type);
            }
            throw ex;
        }

        if (idempotent) {
            idempotencyService.complete(
                    account.getCustomerId(), accountId, idempotencyKey,
                    201, serialize(response)
            );
        }

        return response;
    }

    private static final int DEFAULT_PAGE = 0;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    @Override
    public PageResponse<LedgerEntryResponse> getMovements(UUID accountId, CustomerContext customer, int page, int size) {
        boolean owned = customer.admin()
                ? accountRepository.existsById(accountId)
                : accountRepository.findByIdAndCustomerId(accountId, customer.customerId()).isPresent();

        if (!owned) {
            throw new AccountNotFoundException(accountId);
        }

        int safePage = Math.max(page, DEFAULT_PAGE);
        int safeSize = size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        PageRequest pageable = PageRequest.of(
                safePage,
                safeSize,
                Sort.by(Sort.Order.desc("entrySeq"), Sort.Order.desc("id"))
        );

        Page<LedgerEntryResponse> movements = ledgerEntryRepository
                .findByAccountId(accountId, pageable)
                .map(ledgerEntryMapper::toResponse);

        return new PageResponse<>(
                movements.getContent(),
                movements.getNumber(),
                movements.getSize(),
                movements.getTotalElements(),
                movements.getTotalPages()
        );
    }

    private static String normalizeCurrency(String currency) {
        if (currency == null || currency.isBlank()) {
            return null;
        }
        return CurrencyCode.of(currency).code();
    }

    private static String hash(
            UUID accountId,
            LedgerEntryType type,
            BigDecimal amount,
            String currency,
            String reference
    ) {
        String payload = accountId + "|" + type.name() + "|"
                + amount.stripTrailingZeros().toPlainString() + "|" + reference;
        if (currency != null) {
            payload = payload + "|" + currency;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private boolean isDuplicateReferenceViolation(DataIntegrityViolationException ex) {
        String message = ex.getMostSpecificCause() != null ? ex.getMostSpecificCause().getMessage() : ex.getMessage();
        if (message == null) {
            return false;
        }
        String normalized = message.toLowerCase();
        return normalized.contains("uq_ledger_account_ref_type")
                || (normalized.contains("duplicate key") && normalized.contains("reference"));
    }

    private LedgerEntryResponse deserialize(String body) {
        try {
            return objectMapper.readValue(body, LedgerEntryResponse.class);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Stored idempotent response is unreadable", ex);
        }
    }

    private String serialize(LedgerEntryResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Could not store idempotent response", ex);
        }
    }
}
