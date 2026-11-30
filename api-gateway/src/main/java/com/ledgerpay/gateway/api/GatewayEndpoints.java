package com.ledgerpay.gateway.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.common.error.NotFoundException;
import com.ledgerpay.common.error.ProblemDetailFactory;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The only endpoints the gateway answers itself instead of routing.
 *
 * <p>{@code @RequestMapping} without a method matches GET, POST, PUT... alike: both endpoints
 * must answer whatever the original request was.
 */
@RestController
public class GatewayEndpoints {

    private static final Logger log = LoggerFactory.getLogger(GatewayEndpoints.class);

    private final ProblemDetailFactory problemDetails;

    public GatewayEndpoints(ProblemDetailFactory problemDetails) {
        this.problemDetails = problemDetails;
    }

    /**
     * Target of every route's {@code fallbackUri}. A route forwards here when its backend cannot
     * be reached, times out, or its circuit breaker is open. The client gets a quick, well-formed
     * 503 instead of a hanging connection or a stack trace.
     */
    @RequestMapping("/fallback/{service}")
    public ProblemDetail fallback(@PathVariable String service, HttpServletRequest request) {
        // After a forward, getRequestURI() is "/fallback/...". The path the client really asked for
        // is kept by the servlet container in this request attribute.
        Object original = request.getAttribute(RequestDispatcher.FORWARD_REQUEST_URI);
        String path = original != null ? original.toString() : request.getRequestURI();

        log.warn("Fallback for {}: {} {} could not be served", service, request.getMethod(), path);
        // The status of the response is taken from the ProblemDetail.
        return problemDetails.create(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "Service unavailable",
                "The service is temporarily unavailable. Please try again shortly", path);
    }

    /**
     * Paths that must never be reachable from outside:
     * <ul>
     *   <li>{@code /internal/**} - service-to-service endpoints (e.g. posting a transfer);</li>
     *   <li>{@code /api/v1/auth/service-token} - only other LedgerPay services ask for service
     *       tokens, and they call auth-service directly, not through the gateway.</li>
     * </ul>
     * The answer is 404 "not found", not 403 "forbidden": 403 would confirm that something is there.
     */
    @RequestMapping({"/internal/**", "/api/v1/auth/service-token"})
    public void blocked() {
        throw new NotFoundException("The requested resource does not exist");
    }
}
