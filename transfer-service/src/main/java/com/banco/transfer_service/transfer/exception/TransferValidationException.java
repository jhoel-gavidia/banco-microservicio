package com.banco.transfer_service.transfer.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.UUID;

@Getter
public class TransferValidationException extends RuntimeException {

    private final HttpStatus status;
    private final String problem;
    private final String title;
    private final UUID accountId;

    private TransferValidationException(
            HttpStatus status,
            String problem,
            String title,
            String message,
            UUID accountId
    ) {
        super(message);
        this.status = status;
        this.problem = problem;
        this.title = title;
        this.accountId = accountId;
    }

    public static TransferValidationException sameAccount(UUID accountId) {
        return new TransferValidationException(
                HttpStatus.BAD_REQUEST,
                "same-account-transfer",
                "Same account transfer",
                "Source and target accounts must be different: " + accountId,
                accountId
        );
    }

    public static TransferValidationException sourceAccountNotFound(UUID accountId) {
        return new TransferValidationException(
                HttpStatus.NOT_FOUND,
                "account-not-found",
                "Account not found",
                "Source account " + accountId + " was not found for this customer",
                accountId
        );
    }

    public static TransferValidationException accountNotActive(
            String role,
            UUID accountId,
            String status
    ) {
        return new TransferValidationException(
                HttpStatus.CONFLICT,
                "account-not-active",
                "Account not active",
                role + " account " + accountId + " is not active: " + status,
                accountId
        );
    }

    public static TransferValidationException currencyMismatch(
            String role,
            UUID accountId,
            String accountCurrency,
            String requestedCurrency
    ) {
        return new TransferValidationException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "currency-mismatch",
                "Currency mismatch",
                role + " account " + accountId + " uses " + accountCurrency
                        + " but the transfer requested " + requestedCurrency,
                accountId
        );
    }
}
