package com.ledgerpay.auth.domain;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * Another LedgerPay service (for example payment-service) that may request a service token.
 * It is the machine equivalent of a user: client ID = user name, client secret = password.
 */
@Entity
@Table(name = "SERVICE_CLIENTS")
public class ServiceClient {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "service_clients_seq")
    @SequenceGenerator(name = "service_clients_seq", sequenceName = "SERVICE_CLIENTS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @Column(name = "CLIENT_ID", nullable = false, updatable = false, length = 100)
    private String clientId;

    /** BCrypt hash of the client secret. */
    @Column(name = "SECRET_HASH", nullable = false, length = 100)
    private String secretHash;

    /** Space-separated, the way OAuth2 writes scopes: {@code "internal"}. */
    @Column(name = "SCOPES", nullable = false, length = 200)
    private String scopes;

    @Column(name = "ENABLED", nullable = false)
    private boolean enabled;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    /** Required by JPA. */
    protected ServiceClient() {
    }

    public static ServiceClient create(String clientId, String secretHash, String scopes, Instant now) {
        ServiceClient client = new ServiceClient();
        client.clientId = clientId;
        client.secretHash = secretHash;
        client.scopes = scopes;
        client.enabled = true;
        client.createdAt = now;
        return client;
    }

    /** Replaces the stored hash, e.g. when the secret in the environment was rotated. */
    public void changeSecretHash(String newSecretHash) {
        this.secretHash = newSecretHash;
    }

    public void disable() {
        this.enabled = false;
    }

    public List<String> scopeList() {
        return Arrays.stream(scopes.trim().split("\\s+")).filter(scope -> !scope.isEmpty()).toList();
    }

    public Long getId() {
        return id;
    }

    public String getClientId() {
        return clientId;
    }

    public String getSecretHash() {
        return secretHash;
    }

    public String getScopes() {
        return scopes;
    }

    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ServiceClient that && clientId != null && clientId.equals(that.getClientId());
    }

    @Override
    public int hashCode() {
        return clientId == null ? 0 : clientId.hashCode();
    }
}
