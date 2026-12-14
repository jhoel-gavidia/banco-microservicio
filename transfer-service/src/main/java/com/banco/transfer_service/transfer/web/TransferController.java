package com.banco.transfer_service.transfer.web;

import com.banco.transfer_service.security.AuthenticatedCustomer;
import com.banco.transfer_service.transfer.dto.CreateTransferRequest;
import com.banco.transfer_service.transfer.dto.PageResponse;
import com.banco.transfer_service.transfer.dto.TransferResponse;
import com.banco.transfer_service.transfer.service.TransferService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transfers")
@RequiredArgsConstructor
public class TransferController {

    private final TransferService transferService;
    private final AuthenticatedCustomer authenticatedCustomer;

    @PostMapping
    public ResponseEntity<TransferResponse> create(
            @Valid @RequestBody CreateTransferRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        TransferResponse created = transferService.create(
                request, authenticatedCustomer.current(), idempotencyKey
        );

        return ResponseEntity
                .created(URI.create("/api/v1/transfers/" + created.id()))
                .body(created);
    }

    @GetMapping("/{id}")
    public TransferResponse getById(
            @PathVariable UUID id
    ) {
        return transferService.getById(id, authenticatedCustomer.current());
    }

    @GetMapping
    public PageResponse<TransferResponse> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return transferService.list(authenticatedCustomer.current(), page, size);
    }
}
