package com.banco.account_service.account.service;

import com.banco.account_service.account.dto.AccountResponse;
import com.banco.account_service.account.dto.AccountSummaryResponse;
import com.banco.account_service.security.CustomerContext;

import java.util.UUID;

public interface AccountService {

    AccountResponse openAccount(
            UUID customerId,
            String number,
            String currency
    );

    AccountResponse getAccountById(UUID accountId, CustomerContext customer);

    AccountSummaryResponse getAccountSummary(UUID accountId);

}
