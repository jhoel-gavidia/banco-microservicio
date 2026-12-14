package com.banco.account_service.ledger.service;

import com.banco.account_service.ledger.dto.LedgerEntryResponse;
import com.banco.account_service.ledger.dto.PageResponse;
import com.banco.account_service.security.CustomerContext;

import java.math.BigDecimal;
import java.util.UUID;

public interface LedgerService {

    LedgerEntryResponse deposit(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String reference,
            String technicalReference,
            String idempotencyKey,
            CustomerContext customer
    );

    LedgerEntryResponse withdraw(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String reference,
            String technicalReference,
            String idempotencyKey,
            CustomerContext customer
    );

    PageResponse<LedgerEntryResponse> getMovements(UUID accountId, CustomerContext customer, int page, int size);
}
