package com.ledgerpay.gateway.filter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Writes one access-log line per request: method, path, status and duration.
 *
 * <p>Deliberately NOT logged: the query string (it can hold personal data), headers (the
 * Authorization header is a credential) and bodies (passwords, amounts, account numbers).
 * The correlation ID and user ID are added to the line by the log pattern from the MDC.
 */
public class RequestLoggingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);

    private final Clock clock;

    public RequestLoggingFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Instant start = clock.instant();
        try {
            filterChain.doFilter(request, response);
        } finally {
            // "finally": the line is written for failed requests too - those are the interesting ones
            long millis = Duration.between(start, clock.instant()).toMillis();
            log.info("{} {} -> {} ({} ms)", request.getMethod(), request.getRequestURI(), response.getStatus(), millis);
        }
    }

    /** Health checks arrive every few seconds from Docker and Kubernetes and would drown the log. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/health");
    }
}
