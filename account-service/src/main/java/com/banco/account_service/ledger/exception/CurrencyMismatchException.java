package com.banco.account_service.ledger.exception;

import lombok.Getter;

import java.util.UUID;

@Getter
public class CurrencyMismatchException extends RuntimeException {

    private final UUID accountId;
    private final String expectedCurrency;
    private final String providedCurrency;

    public CurrencyMismatchException(
            UUID accountId,
            String expectedCurrency,
            String providedCurrency
    ) {
        super("Account " + accountId + " uses " + expectedCurrency
                + " but the movement requested " + providedCurrency);
        this.accountId = accountId;
        this.expectedCurrency = expectedCurrency;
        this.providedCurrency = providedCurrency;
    }
}
