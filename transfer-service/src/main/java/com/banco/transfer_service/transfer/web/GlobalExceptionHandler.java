package com.banco.transfer_service.transfer.web;

import com.banco.transfer_service.client.AccountServiceException;
import com.banco.transfer_service.client.AccountServiceUnavailableException;
import com.banco.transfer_service.correlation.CorrelationContext;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import com.banco.transfer_service.idempotency.exception.IdempotencyKeyInProgressException;
import com.banco.transfer_service.idempotency.exception.IdempotencyKeyReusedException;
import com.banco.transfer_service.security.SecurityProblems;
import com.banco.transfer_service.transfer.exception.TransferNotFoundException;
import com.banco.transfer_service.transfer.exception.TransferValidationException;
import com.banco.transfer_service.transfer.receipt.dto.ReceiptResponse;
import com.banco.transfer_service.transfer.receipt.exception.ReceiptFailedException;
import com.banco.transfer_service.transfer.receipt.exception.ReceiptIntegrityException;
import com.banco.transfer_service.transfer.receipt.exception.ReceiptInvalidFileException;
import com.banco.transfer_service.transfer.receipt.exception.ReceiptNotFoundException;
import com.banco.transfer_service.transfer.receipt.exception.ReceiptStorageUnavailableException;
import com.banco.transfer_service.transfer.receipt.exception.ReceiptUploadPendingException;
import com.banco.transfer_service.transfer.receipt.web.ReceiptController;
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
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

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
    public ResponseEntity<ProblemDetail> handleIdempotencyKeyInProgress(
            IdempotencyKeyInProgressException ex
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/idempotency-key-in-progress"));
        problem.setTitle("Idempotency-Key in progress");

        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(TransferNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleTransferNotFound(TransferNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/transfer-not-found"));
        problem.setTitle("Transfer not found");

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(withCorrelation(problem));
    }

    @ExceptionHandler(TransferValidationException.class)
    public ResponseEntity<ProblemDetail> handleTransferValidation(TransferValidationException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        problem.setType(URI.create("https://banco.local/problems/" + ex.getProblem()));
        problem.setTitle(ex.getTitle());
        if (ex.getAccountId() != null) {
            problem.setProperty("accountId", ex.getAccountId());
        }

        return ResponseEntity.status(ex.getStatus()).body(withCorrelation(problem));
    }

    @ExceptionHandler(ReceiptInvalidFileException.class)
    public ResponseEntity<ProblemDetail> handleReceiptInvalidFile(ReceiptInvalidFileException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setType(URI.create("https://banco.local/problems/receipt-invalid-file"));
        problem.setTitle("Invalid receipt file");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(withCorrelation(problem));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemDetail> handleMaxUpload(MaxUploadSizeExceededException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Receipt file exceeds the allowed size"
        );
        problem.setType(URI.create("https://banco.local/problems/receipt-invalid-file"));
        problem.setTitle("Invalid receipt file");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(withCorrelation(problem));
    }

    @ExceptionHandler(ReceiptNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleReceiptNotFound(ReceiptNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(URI.create("https://banco.local/problems/receipt-not-found"));
        problem.setTitle("Receipt not found");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(withCorrelation(problem));
    }

    @ExceptionHandler(ReceiptIntegrityException.class)
    public ResponseEntity<ProblemDetail> handleReceiptIntegrity(ReceiptIntegrityException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
        problem.setType(URI.create("https://banco.local/problems/receipt-integrity-failed"));
        problem.setTitle("Receipt integrity failed");
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(withCorrelation(problem));
    }

    @ExceptionHandler(ReceiptFailedException.class)
    public ResponseEntity<ProblemDetail> handleReceiptFailed(ReceiptFailedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(URI.create("https://banco.local/problems/receipt-failed"));
        problem.setTitle("Receipt failed");
        problem.setProperty("receipt", ex.getReceipt());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(withCorrelation(problem));
    }

    @ExceptionHandler(ReceiptStorageUnavailableException.class)
    public ResponseEntity<ProblemDetail> handleReceiptStorageUnavailable(ReceiptStorageUnavailableException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/receipt-storage-unavailable"));
        problem.setTitle("Receipt storage unavailable");
        problem.setProperty("receiptId", ex.getReceiptId());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(withCorrelation(problem));
    }

    @ExceptionHandler(ReceiptUploadPendingException.class)
    public ResponseEntity<ReceiptResponse> handleReceiptPending(ReceiptUploadPendingException ex) {
        return ResponseEntity.accepted()
                .location(ReceiptController.receiptLocation(ex.getReceipt().transferId(), ex.getReceipt().id()))
                .body(ex.getReceipt());
    }

    @ExceptionHandler(AccountServiceException.class)
    public ResponseEntity<ProblemDetail> handleAccountService(AccountServiceException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatus().value());
        if (status == null) {
            status = HttpStatus.BAD_GATEWAY;
        }

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        problem.setType(URI.create("https://banco.local/problems/account-service-error"));
        problem.setTitle("Account service error");
        problem.setProperty("accountId", ex.getAccountId());

        return ResponseEntity.status(status).body(withCorrelation(problem));
    }

    @ExceptionHandler(AccountServiceUnavailableException.class)
    public ResponseEntity<ProblemDetail> handleAccountServiceUnavailable(
            AccountServiceUnavailableException ex
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage()
        );
        problem.setType(URI.create("https://banco.local/problems/account-service-unavailable"));
        problem.setTitle("Account service unavailable");

        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(withCorrelation(problem));
    }

    @ExceptionHandler(CallNotPermittedException.class)
    public ResponseEntity<ProblemDetail> handleCircuitOpen(CallNotPermittedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, "account-service circuit breaker is open"
        );
        problem.setType(URI.create("https://banco.local/problems/account-service-circuit-open"));
        problem.setTitle("Account service circuit open");

        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(withCorrelation(problem));
    }

    @ExceptionHandler(BulkheadFullException.class)
    public ResponseEntity<ProblemDetail> handleBulkheadFull(BulkheadFullException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, "account-service has no capacity available"
        );
        problem.setType(URI.create("https://banco.local/problems/account-service-bulkhead-full"));
        problem.setTitle("Account service bulkhead full");

        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(withCorrelation(problem));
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
