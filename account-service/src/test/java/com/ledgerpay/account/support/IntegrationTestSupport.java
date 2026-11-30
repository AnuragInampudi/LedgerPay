package com.ledgerpay.account.support;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.oracle.OracleContainer;

/**
 * Base class of the integration tests (*IT) of account-service: one real Oracle in Docker,
 * started once and shared by all test classes (the singleton-container pattern; see the same
 * class in auth-service for the reasoning).
 */
@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

    @ServiceConnection
    protected static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    static {
        ORACLE.start();
    }
}
