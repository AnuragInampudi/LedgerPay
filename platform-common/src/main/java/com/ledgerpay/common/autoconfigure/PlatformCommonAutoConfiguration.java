package com.ledgerpay.common.autoconfigure;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import com.ledgerpay.common.error.GlobalExceptionHandler;
import com.ledgerpay.common.error.ProblemDetailFactory;
import com.ledgerpay.common.money.MoneyJacksonModule;
import com.ledgerpay.common.security.LedgerPayJwtAuthenticationConverter;
import com.ledgerpay.common.security.LedgerPayJwtDecoders;
import com.ledgerpay.common.security.ResourceServerProperties;
import com.ledgerpay.common.security.SecurityProblemHandler;
import com.ledgerpay.common.web.CorrelationIdFilter;

import tools.jackson.databind.json.JsonMapper;

/**
 * Makes a service get the LedgerPay basics just by having {@code platform-common} on its classpath.
 *
 * <p>A service's component scan only covers its own package ({@code com.ledgerpay.account...}), so
 * it would never find classes in {@code com.ledgerpay.common}. Instead, Spring Boot reads the file
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports} from
 * every jar and loads the classes listed there. This class is listed in ours. It is the same
 * mechanism Spring Boot's own starters use.
 *
 * <p>{@code @ConditionalOnMissingBean} means "only if the service did not define its own": a test
 * can replace the {@link Clock} with a fixed one, and this default steps aside.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(ResourceServerProperties.class)
public class PlatformCommonAutoConfiguration {

    /** The one clock of the application. Domain code asks this bean for the time, never Instant.now(). */
    @Bean
    @ConditionalOnMissingBean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    @ConditionalOnMissingBean
    public ProblemDetailFactory problemDetailFactory(Clock clock) {
        return new ProblemDetailFactory(clock);
    }

    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler globalExceptionHandler(ProblemDetailFactory problemDetailFactory) {
        return new GlobalExceptionHandler(problemDetailFactory);
    }

    /**
     * {@code ObjectProvider} is "this bean, if there is one": normally Spring Boot's own JsonMapper
     * is used, and a plain one is created only where Boot's Jackson configuration is absent.
     */
    @Bean
    @ConditionalOnMissingBean
    public SecurityProblemHandler securityProblemHandler(ProblemDetailFactory problemDetailFactory,
                                                         ObjectProvider<JsonMapper> jsonMapper) {
        return new SecurityProblemHandler(problemDetailFactory, jsonMapper.getIfAvailable(() -> JsonMapper.builder().build()));
    }

    /**
     * Registered with the highest precedence so it runs before every other filter, including
     * Spring Security: even a request rejected with 401 is logged with a correlation ID.
     */
    @Bean
    public FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
        FilterRegistrationBean<CorrelationIdFilter> registration = new FilterRegistrationBean<>(new CorrelationIdFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    /** Spring Boot adds every Jackson module bean to the JsonMapper it builds. */
    @Bean
    public MoneyJacksonModule moneyJacksonModule() {
        return new MoneyJacksonModule();
    }

    @Bean
    @ConditionalOnMissingBean
    public LedgerPayJwtAuthenticationConverter ledgerPayJwtAuthenticationConverter() {
        return new LedgerPayJwtAuthenticationConverter();
    }

    /**
     * The token verifier for services that only ACCEPT tokens (everything except auth-service).
     * It exists only when the service names auth-service's JWKS URL in
     * {@code ledgerpay.security.resource-server.jwk-set-uri}, and steps aside if the service
     * defines a {@code JwtDecoder} itself - auth-service does, because it has the key locally.
     */
    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    @ConditionalOnProperty("ledgerpay.security.resource-server.jwk-set-uri")
    public JwtDecoder ledgerPayJwtDecoder(ResourceServerProperties properties, Clock clock) {
        return LedgerPayJwtDecoders.fromJwkSetUri(
                properties.jwkSetUri(), properties.issuer(), properties.audience(), clock);
    }
}
