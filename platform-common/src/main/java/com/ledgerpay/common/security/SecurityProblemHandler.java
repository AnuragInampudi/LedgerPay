package com.ledgerpay.common.security;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import com.ledgerpay.common.error.ProblemDetailFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes LedgerPay's JSON error format for requests that Spring Security itself rejects.
 *
 * <p>Security runs as servlet filters, BEFORE the request reaches Spring MVC. An exception thrown
 * there never gets to {@code GlobalExceptionHandler} (a {@code @RestControllerAdvice} only sees
 * exceptions from controllers). Spring Security instead calls two callbacks, which this class
 * implements:
 * <ul>
 *   <li>{@link AuthenticationEntryPoint} - "who are you?": no token, or an invalid or expired
 *       one. Answer: 401.</li>
 *   <li>{@link AccessDeniedHandler} - "I know who you are, and the answer is no": a valid token
 *       without the required role or scope. Answer: 403.</li>
 * </ul>
 *
 * <p>Each service plugs it in:
 * {@code http.exceptionHandling(e -> e.authenticationEntryPoint(handler).accessDeniedHandler(handler))}
 * and, for JWT errors, {@code oauth2ResourceServer(o -> o.authenticationEntryPoint(handler))}.
 */
public class SecurityProblemHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

    private final ProblemDetailFactory problemDetails;
    private final JsonMapper jsonMapper;

    public SecurityProblemHandler(ProblemDetailFactory problemDetails, JsonMapper jsonMapper) {
        this.problemDetails = problemDetails;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        // Tells a standards-following client which authentication scheme to use.
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        // Deliberately the same vague text for "missing", "expired" and "forged": details help attackers.
        write(response, problemDetails.create(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication required",
                "A valid access token is required to access this resource", request.getRequestURI()));
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException {
        write(response, problemDetails.create(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied",
                "You are not allowed to perform this action", request.getRequestURI()));
    }

    private void write(HttpServletResponse response, ProblemDetail problem) throws IOException {
        response.setStatus(problem.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        jsonMapper.writeValue(response.getOutputStream(), toMap(problem));
    }

    /**
     * Spring MVC flattens a ProblemDetail's extra properties into the top level of the JSON. We
     * are outside Spring MVC here, so we build the same flat structure by hand.
     */
    private static Map<String, Object> toMap(ProblemDetail problem) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", problem.getType().toString());
        body.put("title", problem.getTitle());
        body.put("status", problem.getStatus());
        body.put("detail", problem.getDetail());
        body.put("instance", problem.getInstance().toString());
        if (problem.getProperties() != null) {
            body.putAll(problem.getProperties());
        }
        return body;
    }
}
