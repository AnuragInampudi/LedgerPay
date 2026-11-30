package com.ledgerpay.payment.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;

import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.web.CorrelationIdFilter;

import feign.RequestInterceptor;
import feign.Response;
import feign.codec.ErrorDecoder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Settings that apply to {@link AccountClient} only.
 *
 * <p>Deliberately NOT annotated with {@code @Configuration}: Feign creates a small private
 * context per client and loads this class into it. As a normal {@code @Configuration} it would
 * also be picked up by component scanning and its beans would apply to every Feign client.
 */
public class AccountClientConfig {

    /**
     * Runs before every request to account-service and adds two headers:
     * the service token (payment-service proving who it is) and the correlation ID of the
     * customer request we are working on, so both services log the same ID.
     */
    @Bean
    RequestInterceptor accountRequestInterceptor(ServiceTokenProvider serviceTokens) {
        return template -> {
            template.header("Authorization", "Bearer " + serviceTokens.token());
            String correlationId = MDC.get(MdcKeys.CORRELATION_ID);
            if (correlationId != null) {
                template.header(CorrelationIdFilter.HEADER_NAME, correlationId);
            }
        };
    }

    /**
     * Turns a non-2xx answer into one of two exceptions - and that distinction drives everything:
     * <ul>
     *   <li>4xx: account-service UNDERSTOOD the request and said no (insufficient funds, frozen
     *       account). {@link AccountServiceRejection}: a final answer; retrying is pointless.</li>
     *   <li>5xx: account-service could not do its job. {@link AccountServiceUnavailableException}:
     *       worth retrying, and it counts as a failure for the circuit breaker.</li>
     * </ul>
     */
    @Bean
    ErrorDecoder accountErrorDecoder(JsonMapper jsonMapper) {
        return (methodKey, response) -> {
            int status = response.status();
            if (status >= 400 && status < 500) {
                JsonNode problem = readBody(response, jsonMapper);
                return new AccountServiceRejection(status, text(problem, "errorCode", "REJECTED"),
                        text(problem, "detail", "The request was rejected"));
            }
            return new AccountServiceUnavailableException("account-service answered HTTP " + status);
        };
    }

    private static JsonNode readBody(Response response, JsonMapper jsonMapper) {
        if (response.body() == null) {
            return jsonMapper.createObjectNode();
        }
        try (var stream = response.body().asInputStream()) {
            return jsonMapper.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return jsonMapper.createObjectNode(); // not a ProblemDetail body; the defaults below apply
        }
    }

    private static String text(JsonNode node, String field, String fallback) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.stringValue() : fallback;
    }
}
