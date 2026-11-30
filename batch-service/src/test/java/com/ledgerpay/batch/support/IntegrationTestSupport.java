package com.ledgerpay.batch.support;

import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.utility.MountableFile;

import com.ledgerpay.batch.service.JobRunService;

/**
 * Base class of batch-service's integration tests: real Oracle and real ActiveMQ in Docker,
 * started once per build.
 *
 * <p>Every test starts from an empty ledger (see {@link #emptyTables()}). The Spring Batch tables
 * are NOT emptied; instead every job start gets a random extra parameter, so each start is a new
 * job instance.
 */
@ActiveProfiles("test")
public abstract class IntegrationTestSupport {

    protected static final Duration PATIENCE = Duration.ofSeconds(60);

    private static final String BROKER_USER = "test-user";
    private static final String BROKER_PASSWORD = "test-broker-password";

    @ServiceConnection
    protected static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    /** Started with this repository's activemq.xml, the same file Docker Compose mounts. */
    protected static final GenericContainer<?> ACTIVEMQ = new GenericContainer<>("apache/activemq-classic:6.2.0")
            .withExposedPorts(61616)
            .withEnv("LEDGERPAY_BROKER_USER", BROKER_USER)
            .withEnv("LEDGERPAY_BROKER_PASSWORD", BROKER_PASSWORD)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of("..", "infra", "activemq", "activemq.xml").toAbsolutePath()),
                    "/opt/apache-activemq/conf/activemq.xml")
            .waitingFor(Wait.forListeningPorts(61616));

    static {
        ORACLE.start();
        ACTIVEMQ.start();
    }

    @DynamicPropertySource
    static void broker(DynamicPropertyRegistry registry) {
        registry.add("spring.activemq.broker-url",
                () -> "tcp://" + ACTIVEMQ.getHost() + ":" + ACTIVEMQ.getMappedPort(61616));
        registry.add("spring.activemq.user", () -> BROKER_USER);
        registry.add("spring.activemq.password", () -> BROKER_PASSWORD);
    }

    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected JobOperator jobOperator;
    @Autowired
    protected JobRepository jobRepository;

    protected LedgerFixture ledger;

    @BeforeEach
    void emptyTables() {
        // children before parents, because of the foreign keys
        for (String table : new String[] {"RECON_DISCREPANCIES", "RECON_RUNS", "OUTBOX_EVENTS", "STATEMENTS",
                "LEDGER_ENTRIES", "JOURNAL_ENTRIES", "ACCOUNTS"}) {
            jdbc.update("DELETE FROM " + table);
        }
        ledger = new LedgerFixture(jdbc);
    }

    /** Starts a job (it runs on another thread) and waits until it has ended, whatever the outcome. */
    protected JobExecution runToEnd(Job job, Map<String, String> parameters) throws Exception {
        Map<String, String> unique = new java.util.HashMap<>(parameters);
        unique.put("runTag", UUID.randomUUID().toString());
        JobExecution started = jobOperator.start(job, JobRunService.parametersOf(unique));
        return waitForEnd(started.getId());
    }

    protected JobExecution waitForEnd(long executionId) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(200))
                .until(() -> !jobRepository.getJobExecution(executionId).isRunning());
        return jobRepository.getJobExecution(executionId);
    }
}
