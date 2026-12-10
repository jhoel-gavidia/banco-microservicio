package com.banco.transfer_service.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Rejects tokens issued for another API or by a client that is not allowed to
 * call this resource server. The issuer signature check alone is not enough:
 * any client of the same realm could otherwise reuse its token here.
 */
public final class JwtAudienceValidator implements OAuth2TokenValidator<Jwt> {

    private static final String ERROR_CODE = "invalid_token";
    private static final String ERROR_DESCRIPTION =
            "The token audience or authorized party is not valid for this service";

    private final String audience;
    private final Set<String> allowedAuthorizedParties;

    public JwtAudienceValidator(String audience, Collection<String> allowedAuthorizedParties) {
        this.audience = Objects.requireNonNull(audience, "Audience is required");
        this.allowedAuthorizedParties = allowedAuthorizedParties.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        if (this.audience.isBlank() || this.allowedAuthorizedParties.isEmpty()) {
            throw new IllegalArgumentException(
                    "JWT audience and at least one authorized party must be configured"
            );
        }
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        List<String> audiences = token.getAudience();
        String authorizedParty = token.getClaimAsString("azp");

        boolean audienceMatches = audiences != null && audiences.contains(audience);
        boolean authorizedPartyMatches = authorizedParty != null
                && allowedAuthorizedParties.contains(authorizedParty);

        if (audienceMatches && authorizedPartyMatches) {
            return OAuth2TokenValidatorResult.success();
        }

        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error(ERROR_CODE, ERROR_DESCRIPTION, null)
        );
    }
}
