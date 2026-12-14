package com.banco.account_service.ledger.web;

import com.banco.account_service.ledger.dto.LedgerEntryResponse;
import com.banco.account_service.ledger.dto.MoneyMovementRequest;
import com.banco.account_service.ledger.dto.PageResponse;
import com.banco.account_service.ledger.service.LedgerService;
import com.banco.account_service.security.AuthenticatedCustomer;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
@RequiredArgsConstructor
public class LedgerController {

    private final LedgerService ledgerService;
    private final AuthenticatedCustomer authenticatedCustomer;

    @PostMapping("/deposits")
    public ResponseEntity<LedgerEntryResponse> deposit(
            @PathVariable UUID accountId,
            @Valid @RequestBody MoneyMovementRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(ledgerService.deposit(
                        accountId, request.amount(), request.currency(), request.reference(),
                        request.technicalReference(), idempotencyKey, authenticatedCustomer.current()
                ));
    }

    @PostMapping("/withdrawals")
    public ResponseEntity<LedgerEntryResponse> withdraw(
            @PathVariable UUID accountId,
            @Valid @RequestBody MoneyMovementRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(ledgerService.withdraw(
                        accountId, request.amount(), request.currency(), request.reference(),
                        request.technicalReference(), idempotencyKey, authenticatedCustomer.current()
                ));
    }

    @GetMapping("/movements")
    public ResponseEntity<PageResponse<LedgerEntryResponse>> getMovements(
            @PathVariable UUID accountId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(
                ledgerService.getMovements(accountId, authenticatedCustomer.current(), page, size)
        );
    }
}
