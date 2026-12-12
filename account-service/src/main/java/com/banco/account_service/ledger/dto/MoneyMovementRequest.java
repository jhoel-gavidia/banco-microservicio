package com.banco.account_service.ledger.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record MoneyMovementRequest(

        @NotNull(message = "amount is required")
        @DecimalMin(value = "0.0001", message = "amount must be greater than zero")
        @Digits(
                integer = 15,
                fraction = 4,
                message = "amount must have at most 15 integer digits and 4 decimals"
        )
        BigDecimal amount,

        @Size(min = 3, max = 3, message = "currency must be a 3-letter ISO 4217 code")
        String currency,

        @NotBlank(message = "reference is required")
        @Size(max = 100, message = "reference must be at most 100 characters")
        String reference,

        @Size(max = 100, message = "technicalReference must be at most 100 characters")
        String technicalReference

) {
}
