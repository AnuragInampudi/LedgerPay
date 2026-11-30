package com.ledgerpay.auth.config;

import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Typed configuration of auth-service. Each nested record binds one block of {@code application.yml}.
 *
 * <p>Why {@code @ConfigurationProperties} records instead of {@code @Value} fields: the settings
 * are grouped, immutable, validated at start-up ({@code @Validated} - a missing value stops the
 * application with a clear message instead of failing on the first request), and a test can
 * simply call the constructor.
 */
public final class AuthProperties {

    private AuthProperties() {
        // holder for the nested records
    }

    /**
     * The RSA key pair used for JWTs. The YAML values are locations such as
     * {@code file:../infra/keys/private.pem}; Spring Security converts a PEM file into a key object.
     */
    @ConfigurationProperties("ledgerpay.security.jwt")
    @Validated
    public record RsaKeyProperties(@NotNull RSAPublicKey publicKey, @NotNull RSAPrivateKey privateKey) {
    }

    /** What goes into the tokens and how long they live. */
    @ConfigurationProperties("ledgerpay.security.token")
    @Validated
    public record TokenProperties(
            @NotBlank String issuer,
            @NotBlank String audience,
            @NotNull Duration accessTokenTtl,
            @NotNull Duration serviceTokenTtl) {
    }

    /** Login lockout: after {@code maxFailedAttempts} wrong passwords the account is locked for {@code lockDuration}. */
    @ConfigurationProperties("ledgerpay.security.lockout")
    @Validated
    public record LockoutProperties(@Min(1) int maxFailedAttempts, @NotNull Duration lockDuration) {
    }

    /**
     * BCrypt work factor: the hash takes 2^strength rounds, so each +1 doubles the time.
     * 12 (about a quarter of a second) in real environments; tests use 4 to stay fast.
     */
    @ConfigurationProperties("ledgerpay.security.password")
    @Validated
    public record PasswordProperties(@Min(4) @Max(16) int bcryptStrength) {
    }

    /** The outbox poller: how many events per run, and after how many failed sends an event is given up. */
    @ConfigurationProperties("ledgerpay.outbox")
    @Validated
    public record OutboxProperties(@Min(1) int batchSize, @Min(1) int maxAttempts) {
    }
}
