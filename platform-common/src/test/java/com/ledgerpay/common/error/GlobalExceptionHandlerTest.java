package com.ledgerpay.common.error;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Boots the tiny {@code TestApplication} and calls it through MockMvc. Nothing here registers the
 * exception handler, the correlation filter or the Money module by hand - so every passing test
 * also proves that the auto-configuration wired them in.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(GlobalExceptionHandlerTest.FixedClockConfig.class)
class GlobalExceptionHandlerTest {

    private static final String PROBLEM_JSON = "application/problem+json";

    /** Replaces the default system clock, so the timestamp in the response is predictable. */
    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-12-01T10:15:30Z"), ZoneOffset.UTC);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Nested
    @DisplayName("business errors (LedgerPayException)")
    class BusinessErrors {

        @Test
        void businessRule_returnsCompleteProblemDetail() throws Exception {
            mockMvc.perform(get("/test/business-rule").header("X-Correlation-Id", "corr-123"))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
                    .andExpect(jsonPath("$.type", is("https://ledgerpay.dev/errors/insufficient-funds")))
                    .andExpect(jsonPath("$.title", is("Insufficient funds")))
                    .andExpect(jsonPath("$.status", is(422)))
                    .andExpect(jsonPath("$.detail", containsString("********1234")))
                    .andExpect(jsonPath("$.instance", is("/test/business-rule")))
                    .andExpect(jsonPath("$.errorCode", is("INSUFFICIENT_FUNDS")))
                    .andExpect(jsonPath("$.correlationId", is("corr-123")))
                    .andExpect(jsonPath("$.timestamp", is("2026-12-01T10:15:30Z")));
        }

        @Test
        void notFound_returns404() throws Exception {
            mockMvc.perform(get("/test/not-found"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode", is("NOT_FOUND")))
                    .andExpect(jsonPath("$.detail", is("Account not found")));
        }

        @Test
        void conflict_returns409() throws Exception {
            mockMvc.perform(get("/test/conflict"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode", is("EMAIL_ALREADY_REGISTERED")))
                    .andExpect(jsonPath("$.title", is("Email already registered")));
        }
    }

    @Nested
    @DisplayName("invalid requests (400)")
    class InvalidRequests {

        @Test
        void invalidBody_listsEveryInvalidField() throws Exception {
            mockMvc.perform(post("/test/transfers")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"description\": \" \"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(PROBLEM_JSON))
                    .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")))
                    .andExpect(jsonPath("$.fieldErrors", hasSize(2)))
                    .andExpect(jsonPath("$.fieldErrors[*].field", hasItem("amount")))
                    .andExpect(jsonPath("$.fieldErrors[*].field", hasItem("description")))
                    .andExpect(jsonPath("$.fieldErrors[0].message", notNullValue()));
        }

        @Test
        void constraintViolation_reportsTheParameterName() throws Exception {
            mockMvc.perform(get("/test/constraint").param("size", "0"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")))
                    .andExpect(jsonPath("$.fieldErrors[0].field", is("size")));
        }

        @Test
        void notJson_returnsMalformedRequest() throws Exception {
            mockMvc.perform(post("/test/transfers").contentType(MediaType.APPLICATION_JSON).content("{ not json"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("MALFORMED_REQUEST")));
        }

        @Test
        @DisplayName("a numeric money amount is rejected by the Money deserializer")
        void numericAmount_returnsMalformedRequest() throws Exception {
            mockMvc.perform(post("/test/transfers")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\": {\"amount\": 10.5, \"currency\": \"USD\"}, \"description\": \"x\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("MALFORMED_REQUEST")));
        }

        @Test
        void missingHeader_namesTheHeader() throws Exception {
            mockMvc.perform(get("/test/header"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("MISSING_HEADER")))
                    .andExpect(jsonPath("$.detail", containsString("Idempotency-Key")));
        }

        @Test
        void wrongParameterType_returnsInvalidParameter() throws Exception {
            mockMvc.perform(get("/test/items/not-a-number"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode", is("INVALID_PARAMETER")))
                    .andExpect(jsonPath("$.detail", containsString("'id'")));
        }
    }

    @Nested
    @DisplayName("framework and security errors")
    class FrameworkErrors {

        @Test
        void optimisticLock_returns409() throws Exception {
            mockMvc.perform(get("/test/optimistic-lock"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode", is("CONCURRENT_MODIFICATION")));
        }

        @Test
        void accessDenied_returns403WithoutLeakingTheReason() throws Exception {
            mockMvc.perform(get("/test/access-denied"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")))
                    .andExpect(content().string(not(containsString("secret"))));
        }

        @Test
        void authenticationFailure_returns401WithoutLeakingTheReason() throws Exception {
            mockMvc.perform(get("/test/unauthenticated"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.errorCode", is("UNAUTHENTICATED")))
                    .andExpect(content().string(not(containsString("secret"))));
        }

        @Test
        void unknownUrl_returns404ProblemDetail() throws Exception {
            mockMvc.perform(get("/no/such/endpoint"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode", is("NOT_FOUND")));
        }

        @Test
        @DisplayName("Spring's own errors keep their status (wrong HTTP method is 405, not 500)")
        void wrongHttpMethod_returns405() throws Exception {
            mockMvc.perform(post("/test/mdc"))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(jsonPath("$.errorCode", is("REQUEST_REJECTED")));
        }

        @Test
        @DisplayName("an unexpected exception gives a generic 500 and never exposes internals")
        void unexpectedException_returnsGeneric500() throws Exception {
            mockMvc.perform(get("/test/boom").header("X-Correlation-Id", "corr-500"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.errorCode", is("INTERNAL_ERROR")))
                    .andExpect(jsonPath("$.correlationId", is("corr-500")))
                    .andExpect(content().string(not(containsString("hunter2"))))
                    .andExpect(content().string(not(containsString("IllegalStateException"))));
        }
    }

    @Nested
    @DisplayName("what the auto-configuration wires in")
    class AutoConfiguredPieces {

        @Test
        void correlationId_isEchoedAndVisibleInMdc() throws Exception {
            mockMvc.perform(get("/test/mdc").header("X-Correlation-Id", "corr-abc"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("X-Correlation-Id", "corr-abc"))
                    .andExpect(jsonPath("$.correlationId", is("corr-abc")));
        }

        @Test
        void correlationId_isGeneratedWhenTheClientSendsNone() throws Exception {
            mockMvc.perform(get("/test/mdc"))
                    .andExpect(header().exists("X-Correlation-Id"))
                    .andExpect(jsonPath("$.correlationId", notNullValue()));
        }

        @Test
        void userId_isVisibleInMdcForAnAuthenticatedCaller() throws Exception {
            mockMvc.perform(get("/test/mdc").with(user("user-42")))
                    .andExpect(jsonPath("$.userId", is("user-42")));
        }

        @Test
        void money_isWrittenWithAStringAmount() throws Exception {
            mockMvc.perform(get("/test/money"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.amount", is("125.50")))
                    .andExpect(jsonPath("$.currency", is("USD")));
        }

        @Test
        void money_isReadFromAStringAmount() throws Exception {
            mockMvc.perform(post("/test/transfers")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"amount\": {\"amount\": \"10\", \"currency\": \"EUR\"}, \"description\": \"rent\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.amount.amount", is("10.00")))
                    .andExpect(jsonPath("$.amount.currency", is("EUR")));
        }
    }
}
