package com.banco.account_service.account.web;

import com.banco.account_service.account.exception.AccountAlreadyExistsException;
import com.banco.account_service.account.exception.AccountNotActiveException;
import com.banco.account_service.account.exception.AccountNotFoundException;
import com.banco.account_service.account.exception.InsufficientFundsException;
import com.banco.account_service.account.exception.InvalidAmountScaleException;
import com.banco.account_service.correlation.CorrelationContext;
import com.banco.account_service.idempotency.exception.IdempotencyKeyInProgressException;
import com.banco.account_service.idempotency.exception.IdempotencyKeyReusedException;
import com.banco.account_service.ledger.exception.CurrencyMismatchException;
import com.banco.account_service.ledger.exception.DuplicateReferenceException;
import com.banco.account_service.security.SecurityProblems;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(AccountNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleAccountNotFound(AccountNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/account-not-found"));
        problem.setTitle("Account not found");

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(withCorrelation(problem));
    }

    @ExceptionHandler(AccountAlreadyExistsException.class)
    public ResponseEntity<ProblemDetail> handleAccountAlreadyExists(AccountAlreadyExistsException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/account-already-exists"));
        problem.setTitle("Account number already in use");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Request validation failed"
        );
        problem.setType(URI.create("https://banco.local/problems/validation-error"));
        problem.setTitle("Validation error");

        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(error ->
                errors.putIfAbsent(error.getField(), error.getDefaultMessage())
        );
        problem.setProperty("errors", errors);

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(withCorrelation(problem));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(HttpMessageNotReadableException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Malformed or unreadable request body"
        );
        problem.setType(URI.create("https://banco.local/problems/malformed-body"));
        problem.setTitle("Malformed request body");

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(withCorrelation(problem));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String detail = String.format(
                "Invalid value '%s' for parameter '%s'", ex.getValue(), ex.getName()
        );
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, detail
        );
        problem.setType(URI.create("https://banco.local/problems/type-mismatch"));
        problem.setTitle("Invalid parameter");

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(withCorrelation(problem));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(IllegalArgumentException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/invalid-argument"));
        problem.setTitle("Invalid argument");

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(withCorrelation(problem));
    }

    @ExceptionHandler(InsufficientFundsException.class)
    public ResponseEntity<ProblemDetail> handleInsufficientFunds(InsufficientFundsException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/insufficient-funds"));
        problem.setTitle("Insufficient funds");
        problem.setProperty("accountId", ex.getAccountId());
        problem.setProperty("requested", ex.getRequested());
        problem.setProperty("available", ex.getAvailable());

        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(withCorrelation(problem));
    }

    @ExceptionHandler(InvalidAmountScaleException.class)
    public ResponseEntity<ProblemDetail> handleInvalidAmountScale(InvalidAmountScaleException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/invalid-amount-scale"));
        problem.setTitle("Invalid amount scale");
        problem.setProperty("currency", ex.getCurrency());
        problem.setProperty("maxFractionDigits", ex.getMaxFractionDigits());
        problem.setProperty("actualFractionDigits", ex.getActualFractionDigits());

        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(withCorrelation(problem));
    }

    @ExceptionHandler(CurrencyMismatchException.class)
    public ResponseEntity<ProblemDetail> handleCurrencyMismatch(CurrencyMismatchException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/currency-mismatch"));
        problem.setTitle("Currency mismatch");
        problem.setProperty("accountId", ex.getAccountId());
        problem.setProperty("expectedCurrency", ex.getExpectedCurrency());
        problem.setProperty("providedCurrency", ex.getProvidedCurrency());

        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                .body(withCorrelation(problem));
    }

    @ExceptionHandler(DuplicateReferenceException.class)
    public ResponseEntity<ProblemDetail> handleDuplicateReference(DuplicateReferenceException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/duplicate-reference"));
        problem.setTitle("Duplicate reference");
        problem.setProperty("accountId", ex.getAccountId());
        problem.setProperty("reference", ex.getReference());
        problem.setProperty("type", ex.getType());

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    public ResponseEntity<ProblemDetail> handleIdempotencyKeyReused(IdempotencyKeyReusedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/idempotency-key-reused"));
        problem.setTitle("Idempotency-Key reused");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(IdempotencyKeyInProgressException.class)
    public ResponseEntity<ProblemDetail> handleIdempotencyKeyInProgress(IdempotencyKeyInProgressException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/idempotency-key-in-progress"));
        problem.setTitle("Idempotency-Key in progress");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(AccountNotActiveException.class)
    public ResponseEntity<ProblemDetail> handleAccountNotActive(AccountNotActiveException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/account-not-active"));
        problem.setTitle("Account not active");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
    public ResponseEntity<ProblemDetail> handleOptimisticLock(Exception ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, "The resource was modified by another request, please retry"
        );
        problem.setType(URI.create("https://banco.local/problems/optimistic-lock-conflict"));
        problem.setTitle("Conflict");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler({
            PessimisticLockingFailureException.class,
            PessimisticLockException.class,
            LockTimeoutException.class,
            CannotAcquireLockException.class
    })
    public ResponseEntity<ProblemDetail> handleLockTimeout(Exception ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, "The resource is temporarily locked, please retry"
        );
        problem.setType(URI.create("https://banco.local/problems/lock-timeout"));
        problem.setTitle("Resource temporarily locked");

        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(withCorrelation(problem));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> handleDataIntegrity(DataIntegrityViolationException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, "The request conflicts with current data"
        );
        problem.setType(URI.create("https://banco.local/problems/data-integrity-violation"));
        problem.setTitle("Data integrity violation");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex) {
        ProblemDetail problem = SecurityProblems.forbidden(ex.getMessage());

        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(withCorrelation(problem));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemDetail> handleAuthentication(AuthenticationException ex) {
        ProblemDetail problem = SecurityProblems.unauthorized(ex.getMessage());

        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(withCorrelation(problem));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ProblemDetail> handleIllegalState(IllegalStateException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "The request could not be completed"
        );
        problem.setType(URI.create("https://banco.local/problems/internal-error"));
        problem.setTitle("Internal Server Error");

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(withCorrelation(problem));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred"
        );
        problem.setType(URI.create("https://banco.local/problems/internal-error"));
        problem.setTitle("Internal Server Error");

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(withCorrelation(problem));
    }

    private ProblemDetail withCorrelation(ProblemDetail problem) {
        problem.setProperty("correlationId", CorrelationContext.current());
        return problem;
    }
}
