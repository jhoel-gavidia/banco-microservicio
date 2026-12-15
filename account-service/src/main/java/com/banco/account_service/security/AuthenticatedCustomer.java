package com.banco.account_service.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class AuthenticatedCustomer {

    private static final String ADMIN_ROLE = "ROLE_ADMIN";
    private static final String INTERNAL_ROLE = "ROLE_ACCOUNT_INTERNAL";

    public CustomerContext current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            throw new MissingCustomerClaimException("No authenticated JWT in the security context");
        }

        boolean internal = hasAuthority(authentication, INTERNAL_ROLE);
        boolean admin = hasAuthority(authentication, ADMIN_ROLE);

        // Internal service accounts are not tied to a bank customer. Endpoints
        // restricted to ACCOUNT_INTERNAL derive the owner from the account row
        // instead of trusting a caller-supplied header.
        UUID customerId = internal ? null : customerIdFromJwt(jwt);
        UUID actorId = parseUuid(jwt.getSubject());

        return new CustomerContext(customerId, actorId, admin, internal);
    }

    private boolean hasAuthority(Authentication authentication, String authority) {
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(authority::equals);
    }

    private UUID customerIdFromJwt(Jwt jwt) {
        String claim = jwt.getClaimAsString("customerId");
        if (claim == null || claim.isBlank()) {
            throw new MissingCustomerClaimException("JWT is missing the customerId claim");
        }
        try {
            return UUID.fromString(claim);
        } catch (IllegalArgumentException ex) {
            throw new MissingCustomerClaimException("JWT has an invalid customerId claim");
        }
    }

    private UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
