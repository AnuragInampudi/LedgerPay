package com.ledgerpay.payment.support;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.activemq.ActiveMQContainer;
import org.testcontainers.oracle.OracleContainer;

import com.github.tomakehurst.wiremock.WireMockServer;

/**
 * Base class of payment-service's integration tests.
 *
 * <p>Real: Oracle and ActiveMQ (Testcontainers, started once per build).
 * Simulated: account-service and auth-service, both played by one WireMock server - because the
 * point of these tests is what payment-service does when its neighbours misbehave, and WireMock
 * lets a test say "answer 503 twice, then 201" or "take 3 seconds".
 */
@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

    @ServiceConnection
    protected static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    @ServiceConnection
    protected static final ActiveMQContainer ACTIVEMQ = new ActiveMQContainer("apache/activemq-classic:6.2.0");

    protected static final WireMockServer REMOTE = new WireMockServer(options().dynamicPort());

    static {
        ORACLE.start();
        ACTIVEMQ.start();
        REMOTE.start();
    }

    /** With a URL configured, the Feign clients call it directly instead of asking Eureka. */
    @DynamicPropertySource
    static void pointClientsAtWireMock(DynamicPropertyRegistry registry) {
        registry.add("ledgerpay.clients.account-service.url", REMOTE::baseUrl);
        registry.add("ledgerpay.clients.auth-service.url", REMOTE::baseUrl);
    }
}
