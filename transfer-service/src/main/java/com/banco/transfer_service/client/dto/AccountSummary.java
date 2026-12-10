package com.banco.transfer_service.client.dto;

import java.util.UUID;

public record AccountSummary(
        UUID id,
        String currency,
        String status
) {
}
