package com.ledgerpay.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import com.ledgerpay.auth.config.JwtTestFixture;
import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.service.JwtTokenService.IssuedToken;
import com.ledgerpay.auth.support.MutableClock;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import tools.jackson.databind.json.JsonMapper;

/** No Spring context: real RSA keys and real signing, wired by hand. */
class JwtTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final JwtTestFixture jwt = new JwtTestFixture();
    private final MutableClock clock = new MutableClock(NOW);
    private final JwtTokenService service = new JwtTokenService(jwt.encoder, JwtTestFixture.TOKENS, clock);
    private final JwtDecoder decoder = jwt.decoder(clock);

    private final User user = User.register("sai@example.com", "hash", "Sai Example", Set.of(Role.CUSTOMER, Role.ADMIN));

    @Test
    void userToken_containsTheClaimsFromTheSpec() {
        IssuedToken token = service.issueUserToken(user);

        Jwt decoded = decoder.decode(token.value());
        assertThat(decoded.getSubject()).isEqualTo(user.getPublicId().toString());
        assertThat(decoded.getClaimAsString("email")).isEqualTo("sai@example.com");
        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("ADMIN", "CUSTOMER");
        assertThat(decoded.getClaimAsString("iss")).isEqualTo("ledgerpay-auth");
        assertThat(decoded.getAudience()).containsExactly("ledgerpay");
        assertThat(decoded.getIssuedAt()).isEqualTo(NOW);
        assertThat(decoded.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        assertThat(decoded.getId()).isNotBlank();
        assertThat(token.expiresInSeconds()).isEqualTo(900);
    }

    @Test
    void userToken_isSignedWithRs256AndNamesItsKey() {
        Jwt decoded = decoder.decode(service.issueUserToken(user).value());

        assertThat(decoded.getHeaders()).containsEntry("alg", "RS256");
        assertThat(decoded.getHeaders().get("kid")).isEqualTo(jwt.jwkSet.getKeys().get(0).getKeyID());
    }

    @Test
    @DisplayName("another service can verify the token using only what the JWKS endpoint publishes")
    void userToken_verifiesAgainstThePublishedJwks() throws Exception {
        // exactly what JwksController returns, turned into JSON text and parsed back - as a client would
        String jwksJson = JsonMapper.builder().build().writeValueAsString(jwt.jwkSet.toPublicJWKSet().toJSONObject());
        RSAKey published = (RSAKey) JWKSet.parse(jwksJson).getKeys().get(0);
        RSAPublicKey publicKey = published.toRSAPublicKey();

        Jwt decoded = NimbusJwtDecoder.withPublicKey(publicKey).build().decode(service.issueUserToken(user).value());

        assertThat(decoded.getSubject()).isEqualTo(user.getPublicId().toString());
    }

    @Test
    @DisplayName("the JWKS document contains the public key only")
    void jwks_doesNotExposeThePrivateKey() {
        String jwksJson = JsonMapper.builder().build().writeValueAsString(jwt.jwkSet.toPublicJWKSet().toJSONObject());

        // "n" and "e" make up an RSA public key; "d", "p", "q" are private parts
        assertThat(jwksJson).contains("\"n\"").contains("\"e\"").contains("\"kid\"");
        assertThat(jwksJson).doesNotContain("\"d\"").doesNotContain("\"p\"").doesNotContain("\"q\"");
    }

    @Test
    void tokenSignedWithAnotherKey_isRejected() {
        JwtTokenService attacker = new JwtTokenService(new JwtTestFixture().encoder, JwtTestFixture.TOKENS, clock);
        String forged = attacker.issueUserToken(user).value();

        assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
    }

    @Test
    void tamperedPayload_isRejected() {
        String token = service.issueUserToken(user).value();
        String[] parts = token.split("\\.");
        // change one character of the payload; the signature no longer matches
        char first = parts[1].charAt(0);
        String tampered = parts[0] + "." + (first == 'a' ? 'b' : 'a') + parts[1].substring(1) + "." + parts[2];

        assertThatThrownBy(() -> decoder.decode(tampered)).isInstanceOf(JwtException.class);
    }

    @Test
    void expiredToken_isRejected() {
        String token = service.issueUserToken(user).value();

        clock.advance(Duration.ofMinutes(17)); // 15 minutes lifetime + the validator's 60 s tolerance, and more

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenForAnotherAudienceOrIssuer_isRejected() {
        var otherAudience = new com.ledgerpay.auth.config.AuthProperties.TokenProperties(
                "ledgerpay-auth", "some-other-system", Duration.ofMinutes(15), Duration.ofMinutes(5));
        var otherIssuer = new com.ledgerpay.auth.config.AuthProperties.TokenProperties(
                "someone-else", "ledgerpay", Duration.ofMinutes(15), Duration.ofMinutes(5));

        String wrongAudience = new JwtTokenService(jwt.encoder, otherAudience, clock).issueUserToken(user).value();
        String wrongIssuer = new JwtTokenService(jwt.encoder, otherIssuer, clock).issueUserToken(user).value();

        assertThatThrownBy(() -> decoder.decode(wrongAudience)).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(wrongIssuer)).isInstanceOf(JwtException.class);
    }

    @Test
    void serviceToken_hasScopeAndShortLifetime_butNoRoles() {
        IssuedToken token = service.issueServiceToken("payment-service", List.of("internal"));

        Jwt decoded = decoder.decode(token.value());
        assertThat(decoded.getSubject()).isEqualTo("payment-service");
        assertThat(decoded.getClaimAsString("scope")).isEqualTo("internal");
        assertThat(decoded.hasClaim("roles")).isFalse();
        assertThat(decoded.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
        assertThat(token.expiresInSeconds()).isEqualTo(300);
    }

    @Test
    void issuedToken_toStringHidesTheToken() {
        IssuedToken token = service.issueUserToken(user);

        assertThat(token.toString()).doesNotContain(token.value()).contains("***");
    }
}
