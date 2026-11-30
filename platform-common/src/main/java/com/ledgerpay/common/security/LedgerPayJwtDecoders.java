package com.ledgerpay.common.security;

import java.time.Clock;
import java.util.List;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Builds the {@link JwtDecoder} every LedgerPay service uses to verify access tokens.
 *
 * <p>A decoder does two things: it checks the SIGNATURE (was this token really issued by
 * auth-service?) and it runs VALIDATORS on the claims. Keeping both here means all services
 * apply exactly the same rules.
 */
public final class LedgerPayJwtDecoders {

    private LedgerPayJwtDecoders() {
        // static factory methods only
    }

    /**
     * A decoder that gets the public key from auth-service's JWKS endpoint.
     *
     * <p>Nothing is downloaded here. The key set is fetched when the first token arrives and is
     * then cached, so a service starts even while auth-service is still down. When a token names
     * a key ID that is not in the cache, the key set is fetched again - that is how a rotated key
     * would be picked up.
     */
    public static JwtDecoder fromJwkSetUri(String jwkSetUri, String issuer, String audience, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(claimValidator(issuer, audience, clock));
        return decoder;
    }

    /**
     * The claim checks. A correctly signed token is still rejected unless ALL of these hold:
     * <ul>
     *   <li>it has not expired ({@code exp}) - measured with the application's Clock;</li>
     *   <li>auth-service issued it ({@code iss});</li>
     *   <li>it was issued for LedgerPay ({@code aud}), not for some other system that happens to
     *       trust the same issuer.</li>
     * </ul>
     */
    public static OAuth2TokenValidator<Jwt> claimValidator(String issuer, String audience, Clock clock) {
        JwtTimestampValidator notExpired = new JwtTimestampValidator();
        notExpired.setClock(clock);
        OAuth2TokenValidator<Jwt> issuedByAuthService = new JwtIssuerValidator(issuer);
        OAuth2TokenValidator<Jwt> meantForLedgerPay = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, audiences -> audiences != null && audiences.contains(audience));
        return new DelegatingOAuth2TokenValidator<>(notExpired, issuedByAuthService, meantForLedgerPay);
    }
}
