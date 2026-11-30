package com.ledgerpay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import com.ledgerpay.common.autoconfigure.PlatformCommonAutoConfiguration;

class LedgerPayJwtDecodersTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final OAuth2TokenValidator<Jwt> validator =
            LedgerPayJwtDecoders.claimValidator("ledgerpay-auth", "ledgerpay", clock);

    /** A token as it looks AFTER its signature was verified: only the claims matter here. */
    private static Jwt.Builder token() {
        return Jwt.withTokenValue("token").header("alg", "RS256")
                .issuer("ledgerpay-auth")
                .audience(List.of("ledgerpay"))
                .issuedAt(NOW.minus(Duration.ofMinutes(1)))
                .expiresAt(NOW.plus(Duration.ofMinutes(14)));
    }

    @Test
    void tokenWithRightIssuerAudienceAndTime_isAccepted() {
        assertThat(validator.validate(token().build()).hasErrors()).isFalse();
    }

    @Test
    void expiredToken_isRejected() {
        Jwt expired = token().issuedAt(NOW.minus(Duration.ofMinutes(30))).expiresAt(NOW.minus(Duration.ofMinutes(15))).build();

        assertThat(validator.validate(expired).hasErrors()).isTrue();
    }

    @Test
    void tokenFromAnotherIssuer_isRejected() {
        assertThat(validator.validate(token().issuer("someone-else").build()).hasErrors()).isTrue();
    }

    @Test
    @DisplayName("a token issued for another system is rejected even though issuer and time are fine")
    void tokenForAnotherAudience_isRejected() {
        assertThat(validator.validate(token().audience(List.of("some-other-system")).build()).hasErrors()).isTrue();
    }

    @Test
    void tokenWithoutAudience_isRejected() {
        Jwt noAudience = Jwt.withTokenValue("token").header("alg", "RS256")
                .issuer("ledgerpay-auth")
                .issuedAt(NOW.minus(Duration.ofMinutes(1)))
                .expiresAt(NOW.plus(Duration.ofMinutes(14)))
                .build();

        assertThat(validator.validate(noAudience).hasErrors()).isTrue();
    }

    @Test
    void tokenListingSeveralAudiences_isAcceptedWhenOursIsAmongThem() {
        assertThat(validator.validate(token().audience(List.of("other", "ledgerpay")).build()).hasErrors()).isFalse();
    }

    @Test
    void resourceServerProperties_defaultToWhatAuthServiceIssues() {
        ResourceServerProperties properties = new ResourceServerProperties("http://auth/jwks.json", null, null);

        assertThat(properties.issuer()).isEqualTo("ledgerpay-auth");
        assertThat(properties.audience()).isEqualTo("ledgerpay");
    }

    @Test
    @DisplayName("the shared JwtDecoder bean exists only when the JWKS location is configured")
    void decoderBean_dependsOnTheJwkSetUriProperty() {
        WebApplicationContextRunner runner = new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PlatformCommonAutoConfiguration.class));

        runner.run(context -> assertThat(context).doesNotHaveBean(JwtDecoder.class));

        // building the decoder does not call the URL: keys are fetched on first use
        runner.withPropertyValues("ledgerpay.security.resource-server.jwk-set-uri=http://localhost:1/jwks.json")
                .run(context -> assertThat(context).hasSingleBean(JwtDecoder.class));
    }

    @Test
    void decoderDefinedByTheService_replacesTheSharedOne() {
        JwtDecoder own = token -> null;

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PlatformCommonAutoConfiguration.class))
                .withPropertyValues("ledgerpay.security.resource-server.jwk-set-uri=http://localhost:1/jwks.json")
                .withBean(JwtDecoder.class, () -> own)
                .run(context -> assertThat(context.getBean(JwtDecoder.class)).isSameAs(own));
    }
}
