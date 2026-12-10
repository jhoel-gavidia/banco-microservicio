package com.banco.account_service.account.dto;

import com.banco.account_service.account.Status;

import java.util.UUID;

public record AccountSummaryResponse(
        UUID id,
        UUID customerId,
        String currency,
        Status status
) {
}
