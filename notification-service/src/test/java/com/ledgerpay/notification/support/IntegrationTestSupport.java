package com.ledgerpay.notification.support;

import java.nio.file.Path;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Base class of notification-service's integration tests: real Oracle, real ActiveMQ, and
 * Mailpit as the mail server - all in Docker, started once per build.
 *
 * <p>The broker is started with THIS repository's {@code infra/activemq/activemq.xml}, the same
 * file Docker Compose mounts. So the tests exercise the real broker rules: clients must log in,
 * and a message that keeps failing lands in {@code DLQ.<queue>} (not in ActiveMQ's shared
 * default dead-letter queue).
 */
@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

    private static final String BROKER_USER = "test-user";
    private static final String BROKER_PASSWORD = "test-broker-password";

    @ServiceConnection
    protected static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    protected static final GenericContainer<?> ACTIVEMQ = new GenericContainer<>("apache/activemq-classic:6.2.0")
            .withExposedPorts(61616)
            // the placeholders in activemq.xml are filled from these environment variables
            .withEnv("LEDGERPAY_BROKER_USER", BROKER_USER)
            .withEnv("LEDGERPAY_BROKER_PASSWORD", BROKER_PASSWORD)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of("..", "infra", "activemq", "activemq.xml").toAbsolutePath()),
                    "/opt/apache-activemq/conf/activemq.xml")
            .waitingFor(Wait.forListeningPorts(61616));

    /** SMTP on 1025, HTTP API on 8025 (used by the tests to look into the inbox). */
    protected static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:latest")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/readyz").forPort(8025));

    static {
        ORACLE.start();
        ACTIVEMQ.start();
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void brokerAndMailServer(DynamicPropertyRegistry registry) {
        registry.add("spring.activemq.broker-url",
                () -> "tcp://" + ACTIVEMQ.getHost() + ":" + ACTIVEMQ.getMappedPort(61616));
        registry.add("spring.activemq.user", () -> BROKER_USER);
        registry.add("spring.activemq.password", () -> BROKER_PASSWORD);
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    protected static String mailpitApi() {
        return "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
    }
}
