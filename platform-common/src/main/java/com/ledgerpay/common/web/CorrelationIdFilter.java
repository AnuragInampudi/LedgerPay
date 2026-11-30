package com.ledgerpay.common.web;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.web.filter.OncePerRequestFilter;

import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.logging.MdcScope;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Gives every HTTP request a correlation ID and makes it visible in all log lines.
 *
 * <p>One user action travels through several services (gateway, payment, account, then JMS to
 * notification). If each of them logs the same ID, one search finds the whole story.
 *
 * <ul>
 *   <li>Reads {@code X-Correlation-Id} from the request, or creates a new UUID if it is absent.</li>
 *   <li>Puts it into the logging MDC for the duration of the request.</li>
 *   <li>Echoes it in the response header, so a client can quote it in a support ticket.</li>
 * </ul>
 *
 * <p>{@link OncePerRequestFilter} guarantees the filter runs once per request even when the
 * request is forwarded internally (for example to the error page).
 */
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Correlation-Id";

    /**
     * The header comes from outside, so it is untrusted input that we are about to write into log
     * files. Accepting only a short, harmless alphabet prevents "log injection" (a value containing
     * line breaks that fakes extra log lines).
     */
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String correlationId = resolve(request.getHeader(HEADER_NAME));
        response.setHeader(HEADER_NAME, correlationId);

        // try-with-resources removes the value from the MDC when the request is finished,
        // also when an exception is thrown. Threads are reused, so this must never be skipped.
        try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, correlationId)) {
            filterChain.doFilter(request, response);
        }
    }

    private static String resolve(String headerValue) {
        if (headerValue != null && SAFE_ID.matcher(headerValue).matches()) {
            return headerValue;
        }
        return UUID.randomUUID().toString();
    }
}
