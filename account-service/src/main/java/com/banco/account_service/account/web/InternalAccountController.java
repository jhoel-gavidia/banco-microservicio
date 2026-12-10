package com.banco.account_service.account.web;

import com.banco.account_service.account.dto.AccountSummaryResponse;
import com.banco.account_service.account.service.AccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/internal/accounts")
@RequiredArgsConstructor
public class InternalAccountController {

    private final AccountService accountService;

    @GetMapping("/{accountId}")
    public ResponseEntity<AccountSummaryResponse> getAccountSummary(
            @PathVariable UUID accountId
    ) {
        return ResponseEntity.ok(accountService.getAccountSummary(accountId));
    }
}
