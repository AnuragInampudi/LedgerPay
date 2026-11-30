package com.ledgerpay.auth.api;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nimbusds.jose.jwk.JWKSet;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Publishes the PUBLIC key as a JWKS ("JSON Web Key Set") document.
 *
 * <p>The other services are configured with this URL. They download the key once, cache it, and
 * verify every incoming token themselves - auth-service is not called per request. The path
 * {@code /.well-known/jwks.json} is the conventional place for it.
 */
@RestController
@Tag(name = "Authentication")
public class JwksController {

    private final Map<String, Object> publicKeys;

    public JwksController(JWKSet jwkSet) {
        // toPublicJWKSet() removes the private parts of every key. Without it, this endpoint would
        // hand out the signing key. Computed once: the key does not change while the service runs.
        this.publicKeys = jwkSet.toPublicJWKSet().toJSONObject();
    }

    @GetMapping("/.well-known/jwks.json")
    @Operation(summary = "Public keys for verifying LedgerPay tokens")
    public Map<String, Object> jwks() {
        return publicKeys;
    }
}
