package com.banco.transfer_service.client;

import com.banco.transfer_service.client.dto.AccountMovementInfo;
import com.banco.transfer_service.client.dto.AccountSummary;

import java.math.BigDecimal;
import java.util.UUID;

public interface AccountServiceClient {

    AccountSummary getAccountSummary(UUID accountId);

    AccountMovementInfo withdraw(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String userReference,
            String technicalReference,
            String idempotencyKey
    );

    AccountMovementInfo deposit(
            UUID accountId,
            BigDecimal amount,
            String currency,
            String userReference,
            String technicalReference,
            String idempotencyKey
    );
}
