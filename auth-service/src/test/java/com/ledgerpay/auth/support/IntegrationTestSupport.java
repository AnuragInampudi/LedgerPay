package com.ledgerpay.auth.support;

import java.nio.file.Path;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.activemq.ActiveMQContainer;
import org.testcontainers.oracle.OracleContainer;

import com.ledgerpay.auth.config.JwtTestFixture;

/**
 * Base class of every integration test (*IT) of auth-service.
 *
 * <p><strong>Testcontainers</strong> starts real Docker containers for the test - the same Oracle
 * and ActiveMQ images as in docker-compose - on random free ports. Tests run against the real
 * database, so Oracle-specific behaviour (sequences, constraints, SKIP LOCKED) is really tested.
 *
 * <p><strong>Singleton containers:</strong> the containers are {@code static} and started once in
 * a static initialiser, so all test classes in one build share them. (Oracle needs about half a
 * minute to start; per-class containers would multiply that.) They are deliberately not
 * annotated with {@code @Container}: JUnit would stop them after each class. Testcontainers
 * removes them itself when the JVM exits.
 *
 * <p><strong>{@code @ServiceConnection}</strong> tells Spring Boot to take the connection details
 * (URL, user, password) from the running container instead of from application.yml.
 */
@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

    @ServiceConnection
    protected static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    @ServiceConnection
    protected static final ActiveMQContainer ACTIVEMQ = new ActiveMQContainer("apache/activemq-classic:6.2.0");

    private static final Path KEY_DIRECTORY = Path.of("target", "test-keys").toAbsolutePath();

    static {
        ORACLE.start();
        ACTIVEMQ.start();
        // a throw-away key pair in PEM files, so the application's real key loading is exercised
        JwtTestFixture.writePemFiles(KEY_DIRECTORY);
    }

    /** Properties whose values are only known at runtime. */
    @DynamicPropertySource
    static void jwtKeyLocations(DynamicPropertyRegistry registry) {
        registry.add("ledgerpay.security.jwt.private-key", () -> KEY_DIRECTORY.resolve("private.pem").toUri().toString());
        registry.add("ledgerpay.security.jwt.public-key", () -> KEY_DIRECTORY.resolve("public.pem").toUri().toString());
    }
}
