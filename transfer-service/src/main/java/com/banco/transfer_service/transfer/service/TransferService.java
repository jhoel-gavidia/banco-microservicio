package com.banco.transfer_service.transfer.service;

import com.banco.transfer_service.security.CustomerContext;
import com.banco.transfer_service.transfer.dto.CreateTransferRequest;
import com.banco.transfer_service.transfer.dto.PageResponse;
import com.banco.transfer_service.transfer.dto.TransferResponse;

import java.util.UUID;

public interface TransferService {

    TransferResponse create(
            CreateTransferRequest request,
            CustomerContext customer,
            String idempotencyKey
    );

    TransferResponse getById(UUID id, CustomerContext customer);

    PageResponse<TransferResponse> list(CustomerContext customer, int page, int size);
}
