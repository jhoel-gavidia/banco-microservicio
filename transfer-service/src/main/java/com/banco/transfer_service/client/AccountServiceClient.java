package com.banco.transfer_service.client;

import com.banco.transfer_service.client.dto.AccountInfo;
import com.banco.transfer_service.client.dto.AccountMovementInfo;
import com.banco.transfer_service.client.dto.AccountSummary;

import java.math.BigDecimal;
import java.util.UUID;

public interface AccountServiceClient {

    AccountInfo getAccount(UUID accountId, UUID customerId);

    AccountSummary getAccountSummary(UUID accountId);

    AccountMovementInfo withdraw(
            UUID accountId,
            UUID customerId,
            BigDecimal amount,
            String currency,
            String reference,
            String idempotencyKey
    );

    AccountMovementInfo deposit(
            UUID accountId,
            UUID customerId,
            BigDecimal amount,
            String currency,
            String reference,
            String idempotencyKey
    );
}
