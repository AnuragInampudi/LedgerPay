package com.ledgerpay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;

import com.ledgerpay.common.error.ProblemDetailFactory;
import com.ledgerpay.common.logging.MdcKeys;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SecurityProblemHandlerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:15:30Z"), ZoneOffset.UTC);
    private final SecurityProblemHandler handler = new SecurityProblemHandler(new ProblemDetailFactory(clock), mapper);

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/accounts");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void missingOrInvalidToken_writes401ProblemDetail() throws Exception {
        MDC.put(MdcKeys.CORRELATION_ID, "corr-401");

        handler.commence(request, response, new BadCredentialsException("JWT expired at 10:00 - secret detail"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");

        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.get("status").intValue()).isEqualTo(401);
        assertThat(body.get("errorCode").stringValue()).isEqualTo("UNAUTHENTICATED");
        assertThat(body.get("type").stringValue()).isEqualTo("https://ledgerpay.dev/errors/unauthenticated");
        assertThat(body.get("instance").stringValue()).isEqualTo("/api/v1/accounts");
        assertThat(body.get("correlationId").stringValue()).isEqualTo("corr-401");
        assertThat(body.get("timestamp").stringValue()).isEqualTo("2026-12-01T10:15:30Z");
        // the reason is never told to the caller
        assertThat(response.getContentAsString()).doesNotContain("secret").doesNotContain("expired");
    }

    @Test
    void validTokenWithoutPermission_writes403ProblemDetail() throws Exception {
        handler.handle(request, response, new AccessDeniedException("needs ROLE_ADMIN - secret detail"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).startsWith("application/problem+json");

        JsonNode body = mapper.readTree(response.getContentAsString());
        assertThat(body.get("errorCode").stringValue()).isEqualTo("ACCESS_DENIED");
        assertThat(body.get("title").stringValue()).isEqualTo("Access denied");
        assertThat(response.getContentAsString()).doesNotContain("secret").doesNotContain("ROLE_ADMIN");
    }
}
