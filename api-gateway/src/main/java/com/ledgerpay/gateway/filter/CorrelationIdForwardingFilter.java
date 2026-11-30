package com.ledgerpay.gateway.filter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.web.CorrelationIdFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Makes sure the request that the gateway forwards carries an {@code X-Correlation-Id} header.
 *
 * <p>{@code CorrelationIdFilter} (from platform-common, runs first) has already decided the ID:
 * the client's own, or a new UUID. But a generated ID lives only in the logging MDC - the
 * incoming request has no such header. The gateway copies the incoming request's headers to the
 * backend, so the backend would generate a DIFFERENT ID and the log trail would break.
 *
 * <p>An {@code HttpServletRequest} cannot be modified, so this filter wraps it in an object that
 * answers "what is header X-Correlation-Id?" with the ID from the MDC. Everything behind this
 * filter, including the proxy, sees the wrapped request.
 */
public class CorrelationIdForwardingFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String correlationId = MDC.get(MdcKeys.CORRELATION_ID);
        if (correlationId == null) {
            filterChain.doFilter(request, response);
            return;
        }
        filterChain.doFilter(new CorrelatedRequest(request, correlationId), response);
    }

    /** A request that reports exactly one X-Correlation-Id header, whatever the original had. */
    private static final class CorrelatedRequest extends HttpServletRequestWrapper {

        private final String correlationId;

        private CorrelatedRequest(HttpServletRequest request, String correlationId) {
            super(request);
            this.correlationId = correlationId;
        }

        private static boolean isCorrelationHeader(String name) {
            return CorrelationIdFilter.HEADER_NAME.equalsIgnoreCase(name); // header names are case-insensitive
        }

        @Override
        public String getHeader(String name) {
            return isCorrelationHeader(name) ? correlationId : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return isCorrelationHeader(name) ? Collections.enumeration(List.of(correlationId)) : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = new ArrayList<>();
            Enumeration<String> original = super.getHeaderNames();
            while (original.hasMoreElements()) {
                String name = original.nextElement();
                if (!isCorrelationHeader(name)) {
                    names.add(name);
                }
            }
            names.add(CorrelationIdFilter.HEADER_NAME);
            return Collections.enumeration(names);
        }
    }
}
