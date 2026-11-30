package com.ledgerpay.auth.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;

import com.ledgerpay.auth.config.AuthProperties.RsaKeyProperties;
import com.ledgerpay.auth.config.AuthProperties.TokenProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;

/**
 * Builds the JWT beans for tests, with a key pair generated on the spot.
 *
 * <p>No private key is ever committed to the repository - not even a "test only" one. A fresh
 * pair per test run costs a few milliseconds and cannot leak.
 *
 * <p>The class sits in the same package as {@link JwtConfig} so it can call its bean methods.
 */
public final class JwtTestFixture {

    public static final TokenProperties TOKENS =
            new TokenProperties("ledgerpay-auth", "ledgerpay", Duration.ofMinutes(15), Duration.ofMinutes(5));

    public final RsaKeyProperties keys;
    public final JWKSet jwkSet;
    public final JwtEncoder encoder;

    private final JwtConfig config = new JwtConfig();

    public JwtTestFixture() {
        this.keys = newKeyPair();
        try {
            this.jwkSet = config.jwkSet(config.rsaJwk(keys));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        this.encoder = config.jwtEncoder(jwkSet);
    }

    public JwtDecoder decoder(Clock clock) {
        return config.jwtDecoder(keys, TOKENS, clock);
    }

    public static RsaKeyProperties newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            return new RsaKeyProperties((RSAPublicKey) pair.getPublic(), (RSAPrivateKey) pair.getPrivate());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a new key pair as PEM files (the format of infra/keys) into {@code directory}, so an
     * integration test can exercise the real "load a PEM file" path of the application.
     */
    public static void writePemFiles(Path directory) {
        RsaKeyProperties pair = newKeyPair();
        try {
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("private.pem"), pem("PRIVATE KEY", pair.privateKey().getEncoded()));
            Files.writeString(directory.resolve("public.pem"), pem("PUBLIC KEY", pair.publicKey().getEncoded()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** PEM = the key's bytes in Base64, 64 characters per line, between BEGIN and END lines. */
    private static String pem(String type, byte[] encoded) {
        String base64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(encoded);
        return "-----BEGIN " + type + "-----\n" + base64 + "\n-----END " + type + "-----\n";
    }
}
