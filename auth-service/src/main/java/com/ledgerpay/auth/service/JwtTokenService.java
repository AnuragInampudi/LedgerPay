package com.ledgerpay.auth.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import com.ledgerpay.auth.config.AuthProperties.TokenProperties;
import com.ledgerpay.auth.domain.User;

/**
 * Creates the two kinds of JWT that LedgerPay uses.
 *
 * <p>A JWT is three Base64 parts separated by dots: header.payload.signature. The payload is
 * only ENCODED, not encrypted - anyone holding a token can read it - so it must never contain a
 * secret. The signature is what makes it trustworthy: change one character of the payload and
 * the signature no longer matches.
 */
@Service
public class JwtTokenService {

    /** A token together with its lifetime, so the API can tell the client when to ask for a new one. */
    public record IssuedToken(String value, long expiresInSeconds) {

        /** Never print a token: whoever has it can act as the user until it expires. */
        @Override
        public String toString() {
            return "IssuedToken[value=***, expiresInSeconds=" + expiresInSeconds + "]";
        }
    }

    private final JwtEncoder jwtEncoder;
    private final TokenProperties properties;
    private final Clock clock;

    public JwtTokenService(JwtEncoder jwtEncoder, TokenProperties properties, Clock clock) {
        this.jwtEncoder = jwtEncoder;
        this.properties = properties;
        this.clock = clock;
    }

    /** Access token for a person: who they are ({@code sub}) and what they may do ({@code roles}). */
    public IssuedToken issueUserToken(User user) {
        List<String> roles = user.getRoles().stream().map(Enum::name).sorted().toList();
        JwtClaimsSet.Builder claims = baseClaims(user.getPublicId().toString(), properties.accessTokenTtl())
                .claim("email", user.getEmail())
                .claim("roles", roles);
        return sign(claims.build(), properties.accessTokenTtl());
    }

    /**
     * Token for another LedgerPay service. It has no roles; its {@code scope} claim (e.g.
     * {@code internal}) opens the {@code /internal/**} endpoints. It is short-lived because it is
     * powerful and the caller can always fetch a new one.
     */
    public IssuedToken issueServiceToken(String clientId, List<String> scopes) {
        JwtClaimsSet.Builder claims = baseClaims(clientId, properties.serviceTokenTtl())
                .claim("scope", String.join(" ", scopes));
        return sign(claims.build(), properties.serviceTokenTtl());
    }

    private JwtClaimsSet.Builder baseClaims(String subject, Duration timeToLive) {
        Instant now = clock.instant();
        return JwtClaimsSet.builder()
                .issuer(properties.issuer())               // iss: who created the token
                .subject(subject)                          // sub: who the token is about
                .audience(List.of(properties.audience()))  // aud: who the token is meant for
                .issuedAt(now)                             // iat
                .expiresAt(now.plus(timeToLive))           // exp: a stolen token stops working here
                .id(UUID.randomUUID().toString());         // jti: unique ID of this token
    }

    private IssuedToken sign(JwtClaimsSet claims, Duration timeToLive) {
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, timeToLive.toSeconds());
    }
}
