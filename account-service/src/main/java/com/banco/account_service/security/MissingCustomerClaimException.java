package com.banco.account_service.security;

import org.springframework.security.core.AuthenticationException;

public class MissingCustomerClaimException extends AuthenticationException {

    public MissingCustomerClaimException(String message) {
        super(message);
    }
}
