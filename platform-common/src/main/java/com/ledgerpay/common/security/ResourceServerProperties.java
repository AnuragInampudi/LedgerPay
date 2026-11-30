package com.ledgerpay.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How a service verifies incoming access tokens ("resource server" = a service that accepts tokens).
 *
 * <pre>
 * ledgerpay:
 *   security:
 *     resource-server:
 *       jwk-set-uri: http://localhost:8081/.well-known/jwks.json
 *       issuer: ledgerpay-auth
 *       audience: ledgerpay
 * </pre>
 *
 * Setting {@code jwk-set-uri} is what switches the shared {@code JwtDecoder} bean on.
 *
 * @param jwkSetUri where auth-service publishes its public key
 * @param issuer    expected {@code iss} claim
 * @param audience  expected entry in the {@code aud} claim
 */
@ConfigurationProperties("ledgerpay.security.resource-server")
public record ResourceServerProperties(String jwkSetUri, String issuer, String audience) {

    /** Defaults match what auth-service puts into its tokens. */
    public ResourceServerProperties {
        issuer = issuer == null ? "ledgerpay-auth" : issuer;
        audience = audience == null ? "ledgerpay" : audience;
    }
}
