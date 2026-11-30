package com.ledgerpay.common.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;

import com.ledgerpay.common.error.GlobalExceptionHandler;
import com.ledgerpay.common.money.MoneyJacksonModule;
import com.ledgerpay.common.security.LedgerPayJwtAuthenticationConverter;
import com.ledgerpay.common.security.SecurityProblemHandler;

/**
 * A context runner starts a minimal Spring context containing only what the test names, so each
 * test runs in milliseconds and shows exactly which condition is being checked.
 */
class PlatformCommonAutoConfigurationTest {

    private final WebApplicationContextRunner webContext = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PlatformCommonAutoConfiguration.class));

    @Test
    void servletWebApplication_getsAllSharedBeans() {
        webContext.run(context -> {
            assertThat(context).hasSingleBean(Clock.class);
            assertThat(context).hasSingleBean(GlobalExceptionHandler.class);
            assertThat(context).hasSingleBean(SecurityProblemHandler.class);
            assertThat(context).hasSingleBean(MoneyJacksonModule.class);
            assertThat(context).hasSingleBean(LedgerPayJwtAuthenticationConverter.class);
            assertThat(context).hasSingleBean(FilterRegistrationBean.class);
        });
    }

    @Test
    void defaultClock_isUtc() {
        webContext.run(context -> assertThat(context.getBean(Clock.class).getZone()).isEqualTo(ZoneOffset.UTC));
    }

    @Test
    void correlationFilter_runsBeforeEveryOtherFilter() {
        webContext.run(context ->
                assertThat(context.getBean(FilterRegistrationBean.class).getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE));
    }

    @Test
    void clockDefinedByTheService_replacesTheDefault() {
        Clock fixed = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

        webContext.withBean(Clock.class, () -> fixed).run(context -> {
            assertThat(context).hasSingleBean(Clock.class);
            assertThat(context.getBean(Clock.class)).isSameAs(fixed);
        });
    }

    @Test
    void nonWebApplication_getsNothing() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PlatformCommonAutoConfiguration.class))
                .run(context -> assertThat(context).doesNotHaveBean(GlobalExceptionHandler.class));
    }
}
