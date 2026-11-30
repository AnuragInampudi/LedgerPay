package com.ledgerpay.gateway.config;

import java.time.Clock;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import com.ledgerpay.gateway.filter.CorrelationIdForwardingFilter;
import com.ledgerpay.gateway.filter.RequestLoggingFilter;

/**
 * Registers the gateway's own servlet filters and fixes their order.
 *
 * <p>Order matters. Filters run from the lowest number to the highest on the way in:
 * <pre>
 *   HIGHEST_PRECEDENCE       CorrelationIdFilter (platform-common)  decide the ID, put it in the MDC
 *   HIGHEST_PRECEDENCE + 1   RequestLoggingFilter                   time everything behind it, incl. security
 *   HIGHEST_PRECEDENCE + 2   CorrelationIdForwardingFilter          expose the ID as a request header
 *   -100                     Spring Security
 *   ...                      DispatcherServlet, then the gateway route
 * </pre>
 */
@Configuration
public class FilterConfig {

    @Bean
    FilterRegistrationBean<RequestLoggingFilter> requestLoggingFilter(Clock clock) {
        FilterRegistrationBean<RequestLoggingFilter> registration = new FilterRegistrationBean<>(new RequestLoggingFilter(clock));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }

    @Bean
    FilterRegistrationBean<CorrelationIdForwardingFilter> correlationIdForwardingFilter() {
        FilterRegistrationBean<CorrelationIdForwardingFilter> registration =
                new FilterRegistrationBean<>(new CorrelationIdForwardingFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }
}
