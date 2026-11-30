package com.ledgerpay.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.logging.logback.StructuredLogEncoder;
import org.springframework.mock.env.MockEnvironment;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.rolling.RollingFileAppender;

/**
 * Loads the shared {@code logback-base.xml} once per Spring profile and inspects the result.
 *
 * <p>Why not {@code @SpringBootTest} with {@code @ActiveProfiles}? Logging is global to the JVM,
 * and Spring Boot configures it only once: a second test context with another profile would
 * silently keep the first configuration, and the test would pass or fail depending on the order.
 * So this test drives Spring Boot's {@link LoggingSystem} directly - the same calls Boot makes
 * at start-up - with an environment that has exactly the profile under test.
 */
class LogbackBaseConfigTest {

    private final LoggingSystem loggingSystem = LoggingSystem.get(getClass().getClassLoader());

    private Logger configureFor(String... activeProfiles) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.application.name", "platform-common-test");
        environment.setActiveProfiles(activeProfiles);

        loggingSystem.cleanUp(); // forget the previous configuration
        loggingSystem.beforeInitialize();
        loggingSystem.initialize(new LoggingInitializationContext(environment), "classpath:logback-spring.xml", null);

        return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    }

    /** Leave the JVM with the plain default configuration for whichever test runs next. */
    @AfterEach
    void restoreDefaultLogging() {
        configureFor();
    }

    @Test
    void noProfile_readableConsoleWithCorrelationAndUserId_noFile() {
        Logger root = configureFor();

        ConsoleAppender<?> console = (ConsoleAppender<?>) root.getAppender("CONSOLE");
        assertThat(console).isNotNull();
        assertThat(console.getEncoder()).isInstanceOf(PatternLayoutEncoder.class);
        String pattern = ((PatternLayoutEncoder) console.getEncoder()).getPattern();
        assertThat(pattern).contains("%X{correlationId:-}").contains("%X{userId:-}");
        assertThat(root.getAppender("FILE")).isNull();
    }

    @Test
    void localProfile_addsARollingFileNamedAfterTheApplication() {
        Logger root = configureFor("local");

        assertThat(root.getAppender("CONSOLE")).isNotNull();
        RollingFileAppender<?> file = (RollingFileAppender<?>) root.getAppender("FILE");
        assertThat(file).isNotNull();
        assertThat(file.getFile()).isEqualTo("logs/platform-common-test.log");
    }

    @Test
    void dockerProfile_writesStructuredJsonToTheConsoleOnly() {
        Logger root = configureFor("docker");

        ConsoleAppender<?> console = (ConsoleAppender<?>) root.getAppender("CONSOLE");
        assertThat(console).isNotNull();
        assertThat(console.getEncoder()).isInstanceOf(StructuredLogEncoder.class);
        assertThat(root.getAppender("FILE")).isNull();
    }

    @Test
    void k8sProfile_writesStructuredJsonToTheConsoleOnly() {
        Logger root = configureFor("k8s");

        ConsoleAppender<?> console = (ConsoleAppender<?>) root.getAppender("CONSOLE");
        assertThat(console.getEncoder()).isInstanceOf(StructuredLogEncoder.class);
        assertThat(root.getAppender("FILE")).isNull();
    }
}
