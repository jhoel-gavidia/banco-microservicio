package com.banco.transfer_service.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JwtAudienceValidatorTest {

    private final JwtAudienceValidator validator = new JwtAudienceValidator(
            "bank-api", List.of("account-service", "transfer-service")
    );

    @Test
    void acceptsTokenWithExpectedAudienceAndAuthorizedParty() {
        assertThat(validator.validate(jwt(List.of("bank-api"), "account-service")).hasErrors())
                .isFalse();
    }

    @Test
    void rejectsTokenForAnotherAudience() {
        assertThat(validator.validate(jwt(List.of("another-api"), "account-service")).hasErrors())
                .isTrue();
    }

    @Test
    void rejectsTokenFromAnUnknownAuthorizedParty() {
        assertThat(validator.validate(jwt(List.of("bank-api"), "untrusted-client")).hasErrors())
                .isTrue();
    }

    @Test
    void rejectsTokenWithoutAuthorizedParty() {
        assertThat(validator.validate(jwt(List.of("bank-api"), null)).hasErrors()).isTrue();
    }

    private Jwt jwt(List<String> audience, String authorizedParty) {
        var builder = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("test-user")
                .audience(audience)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300));

        if (authorizedParty != null) {
            builder.claim("azp", authorizedParty);
        }

        return builder.build();
    }
}
