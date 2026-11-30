package com.ledgerpay.gateway;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * Plays auth-service in the gateway tests: owns an RSA key pair generated for this test run,
 * publishes its public half as JWKS JSON and signs tokens with the private half.
 */
final class TestTokens {

    private final RSAKey key;

    TestTokens() {
        try {
            this.key = new RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256)
                    .keyID(UUID.randomUUID().toString()).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What auth-service would answer on GET /.well-known/jwks.json. */
    String jwksJson() {
        return new JWKSet(key).toPublicJWKSet().toString();
    }

    String customer() {
        return token("ledgerpay-auth", "ledgerpay", Instant.now().plusSeconds(600), List.of("CUSTOMER"));
    }

    String admin() {
        return token("ledgerpay-auth", "ledgerpay", Instant.now().plusSeconds(600), List.of("ADMIN"));
    }

    String expired() {
        return token("ledgerpay-auth", "ledgerpay", Instant.now().minusSeconds(600), List.of("CUSTOMER"));
    }

    String forAnotherAudience() {
        return token("ledgerpay-auth", "some-other-system", Instant.now().plusSeconds(600), List.of("CUSTOMER"));
    }

    /** Signed by a DIFFERENT key that claims our key's ID: what a forger without the private key could produce. */
    String forged() {
        return new TestTokens().sign(key.getKeyID(),
                claims("ledgerpay-auth", "ledgerpay", Instant.now().plusSeconds(600), List.of("ADMIN")));
    }

    private String token(String issuer, String audience, Instant expiresAt, List<String> roles) {
        return sign(key.getKeyID(), claims(issuer, audience, expiresAt, roles));
    }

    private static JWTClaimsSet claims(String issuer, String audience, Instant expiresAt, List<String> roles) {
        return new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(UUID.randomUUID().toString())
                .claim("roles", roles)
                .issueTime(Date.from(expiresAt.minusSeconds(900)))
                .expirationTime(Date.from(expiresAt))
                .build();
    }

    private String sign(String keyId, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
