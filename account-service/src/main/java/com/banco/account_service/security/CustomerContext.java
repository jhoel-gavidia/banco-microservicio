package com.banco.account_service.security;

import java.util.UUID;

public record CustomerContext(UUID customerId, UUID actorId, boolean admin, boolean internal) {

    public String actorType() {
        if (internal) {
            return "INTERNAL";
        }
        if (admin) {
            return "ADMIN";
        }
        return "USER";
    }

    public String source() {
        return internal ? "INTERNAL" : "API";
    }
}
