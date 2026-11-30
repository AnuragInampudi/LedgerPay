package com.ledgerpay.auth.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.ledgerpay.auth.config.AuthProperties.RsaKeyProperties;
import com.ledgerpay.auth.config.AuthProperties.TokenProperties;
import com.ledgerpay.common.security.LedgerPayJwtDecoders;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/**
 * Everything needed to sign and to verify JWTs with RS256.
 *
 * <p>RS256 is asymmetric: tokens are SIGNED with the private key and VERIFIED with the public
 * key. Only auth-service has the private key. Every other service downloads the public key
 * from {@code /.well-known/jwks.json} and can check a token, but can never create one. With a
 * shared-secret algorithm (HS256), every service that can verify could also forge tokens.
 */
@Configuration
public class JwtConfig {

    /**
     * The key pair as a JWK ("JSON Web Key"). The {@code kid} (key ID) is a fingerprint of the
     * key; it is written into each token's header so a verifier knows which key to use. That is
     * what makes key rotation possible: publish the new key next to the old one for a while.
     */
    @Bean
    RSAKey rsaJwk(RsaKeyProperties keys) throws JOSEException {
        return new RSAKey.Builder(keys.publicKey())
                .privateKey(keys.privateKey())
                .keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256)
                .keyIDFromThumbprint()
                .build();
    }

    @Bean
    JWKSet jwkSet(RSAKey rsaJwk) {
        return new JWKSet(rsaJwk);
    }

    /** Creates signed tokens. */
    @Bean
    JwtEncoder jwtEncoder(JWKSet jwkSet) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(jwkSet));
    }

    /**
     * Verifies tokens presented to auth-service itself (e.g. on {@code GET /api/v1/auth/me}).
     *
     * <p>The other services build their decoder from the JWKS URL; auth-service has the public
     * key in memory and uses it directly. The claim checks (expiry, issuer, audience) are the
     * shared ones from {@code platform-common}, so every service applies identical rules.
     */
    @Bean
    JwtDecoder jwtDecoder(RsaKeyProperties keys, TokenProperties tokens, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(keys.publicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(LedgerPayJwtDecoders.claimValidator(tokens.issuer(), tokens.audience(), clock));
        return decoder;
    }
}
