package com.ledgerpay.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cloud.context.refresh.ContextRefresher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.JmsHeaders;
import com.ledgerpay.payment.job.PaymentVerifier;
import com.ledgerpay.payment.support.IntegrationTestSupport;
import com.ledgerpay.payment.support.MutableClock;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * payment-service started for real against Oracle and ActiveMQ, with account-service and
 * auth-service simulated by WireMock. These are the tests that show what happens when the
 * network between two services goes wrong.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PaymentFlowIT.TestClock.class)
class PaymentFlowIT extends IntegrationTestSupport {

    private static final Instant START = Instant.parse("2026-12-01T10:00:00Z");
    private static final String TRANSFERS = "/internal/v1/transfers";
    private static final String SOURCE_NUMBER = "123456781236";
    private static final String DESTINATION_NUMBER = "223456781235";

    @TestConfiguration
    static class TestClock {
        @Bean
        MutableClock clock() {
            return new MutableClock(START);
        }
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private MutableClock clock;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private JmsTemplate jmsTemplate;
    @Autowired
    private CircuitBreaker accountCircuitBreaker;
    @Autowired
    private PaymentVerifier verifier;
    @Autowired
    private ContextRefresher contextRefresher;
    @Autowired
    private ConfigurableEnvironment environment;
    @Autowired
    private com.ledgerpay.payment.service.IdempotencyStore idempotencyStore;

    /** Every test gets its own customer and account, so tests never see each other's payments. */
    private UUID userId;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        clock.set(START);
        accountCircuitBreaker.reset();
        REMOTE.resetAll();
        userId = UUID.randomUUID();
        accountId = UUID.randomUUID();

        // auth-service: hand out a service token
        REMOTE.stubFor(WireMock.post(urlEqualTo("/api/v1/auth/service-token"))
                .willReturn(json(200, "{\"accessToken\":\"service-token-123\",\"expiresIn\":300}")));
        // account-service: the source account belongs to this test's user
        accountBelongsTo(accountId, userId);
    }

    // ---------------------------------------------------------------- helpers

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(int status, String body) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body);
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder problem(int status, String errorCode) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/problem+json")
                .withBody("{\"status\":%d,\"errorCode\":\"%s\",\"detail\":\"%s from account-service\"}"
                        .formatted(status, errorCode, errorCode));
    }

    private void accountBelongsTo(UUID account, UUID owner) {
        REMOTE.stubFor(WireMock.get(urlEqualTo("/internal/v1/accounts/" + account + "/owner"))
                .willReturn(json(200, """
                        {"accountId":"%s","ownerUserId":"%s","currency":"USD","status":"ACTIVE","accountNumber":"%s"}
                        """.formatted(account, owner, SOURCE_NUMBER))));
    }

    private void transfersSucceed() {
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(json(201,
                "{\"journalId\":\"" + UUID.randomUUID() + "\",\"reference\":\"x\",\"status\":\"POSTED\"}")));
    }

    private RequestPostProcessor customer() {
        return tokenWith(userId, "ROLE_CUSTOMER");
    }

    private static RequestPostProcessor tokenWith(UUID subject, String authority) {
        List<GrantedAuthority> granted = List.of(new SimpleGrantedAuthority(authority));
        return jwt().jwt(token -> token.subject(subject.toString())).authorities(granted);
    }

    private String body(String amount) {
        return """
                {"sourceAccountId":"%s","destinationAccountNumber":"%s","amount":"%s","currency":"USD","description":"rent"}
                """.formatted(accountId, DESTINATION_NUMBER, amount);
    }

    private MvcResult pay(UUID key, String amount) throws Exception {
        return mockMvc.perform(post("/api/v1/payments").with(customer())
                        .header("Idempotency-Key", key)
                        .header("X-Correlation-Id", "corr-" + key)
                        .contentType(MediaType.APPLICATION_JSON).content(body(amount)))
                .andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    private String statusInDatabase(String paymentId) {
        return jdbcTemplate.queryForObject("SELECT STATUS FROM PAYMENTS WHERE PUBLIC_ID = ?", String.class, paymentId);
    }

    private int paymentsOfUser() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM PAYMENTS WHERE PAYER_USER_ID = ?", Integer.class,
                userId.toString());
    }

    private Message eventFor(String paymentId) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                "SELECT STATUS FROM OUTBOX_EVENTS WHERE AGGREGATE_ID = ?", String.class, paymentId)).isEqualTo("PUBLISHED"));
        String eventId = jdbcTemplate.queryForObject(
                "SELECT EVENT_ID FROM OUTBOX_EVENTS WHERE AGGREGATE_ID = ?", String.class, paymentId);
        jmsTemplate.setReceiveTimeout(10_000);
        return jmsTemplate.receiveSelected(Destinations.PAYMENT_EVENTS, JmsHeaders.EVENT_ID + " = '" + eventId + "'");
    }

    // ---------------------------------------------------------------- happy path

    @Test
    @DisplayName("a payment is COMPLETED, the transfer carried the service token, and an event is published")
    void happyPath() throws Exception {
        transfersSucceed();
        UUID key = UUID.randomUUID();

        MvcResult result = pay(key, "250.00");

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode payment = json(result);
        String paymentId = payment.get("id").stringValue();
        assertThat(payment.get("status").stringValue()).isEqualTo("COMPLETED");
        assertThat(payment.get("amount").get("amount").stringValue()).isEqualTo("250.00");
        assertThat(payment.get("sourceAccountMasked").stringValue()).isEqualTo("********1236");
        assertThat(payment.get("destinationAccountMasked").stringValue()).isEqualTo("********1235");

        // what account-service received
        REMOTE.verify(1, postRequestedFor(urlEqualTo(TRANSFERS))
                .withHeader("Authorization", equalTo("Bearer service-token-123"))
                .withHeader("X-Correlation-Id", equalTo("corr-" + key))
                .withRequestBody(matchingJsonPath("$.reference", equalTo(paymentId)))
                .withRequestBody(matchingJsonPath("$.amount", equalTo("250.00")))
                .withRequestBody(matchingJsonPath("$.initiatedByUserId", equalTo(userId.toString()))));

        // outbox -> JMS
        Message message = eventFor(paymentId);
        assertThat(message.getStringProperty(JmsHeaders.EVENT_TYPE)).isEqualTo("PaymentCompleted");
        assertThat(message.getStringProperty(JmsHeaders.CORRELATION_ID)).isEqualTo("corr-" + key);
        JsonNode event = jsonMapper.readTree(((TextMessage) message).getText());
        assertThat(event.get("paymentId").stringValue()).isEqualTo(paymentId);
        assertThat(event.get("amount").stringValue()).isEqualTo("250.00");
        assertThat(event.get("destinationAccountMasked").stringValue()).isEqualTo("********1235");
    }

    // ---------------------------------------------------------------- resilience

    @Test
    @DisplayName("503, 503, then 201: the retry succeeds and the payment is COMPLETED")
    void retriesAfterTemporaryFailures() throws Exception {
        // a WireMock "scenario" is a small state machine: each stub answers once and moves on
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).inScenario("flaky").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(problem(503, "SERVICE_UNAVAILABLE")).willSetStateTo("second"));
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).inScenario("flaky").whenScenarioStateIs("second")
                .willReturn(problem(503, "SERVICE_UNAVAILABLE")).willSetStateTo("recovered"));
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).inScenario("flaky").whenScenarioStateIs("recovered")
                .willReturn(json(201, "{\"journalId\":\"" + UUID.randomUUID() + "\",\"status\":\"POSTED\"}")));

        JsonNode payment = json(pay(UUID.randomUUID(), "10.00"));

        assertThat(payment.get("status").stringValue()).isEqualTo("COMPLETED");
        REMOTE.verify(3, postRequestedFor(urlEqualTo(TRANSFERS)));
    }

    @Test
    @DisplayName("every attempt of one payment sends the SAME reference - that is what makes the retry safe")
    void retriesUseTheSameReference() throws Exception {
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(problem(503, "SERVICE_UNAVAILABLE")));

        String paymentId = json(pay(UUID.randomUUID(), "10.00")).get("id").stringValue();

        REMOTE.verify(3, postRequestedFor(urlEqualTo(TRANSFERS))
                .withRequestBody(matchingJsonPath("$.reference", equalTo(paymentId))));
    }

    @Test
    @DisplayName("422 insufficient funds: FAILED, exactly ONE call (a business answer is never retried)")
    void businessRejectionIsNotRetried() throws Exception {
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(problem(422, "INSUFFICIENT_FUNDS")));

        MvcResult result = pay(UUID.randomUUID(), "10.00");

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode payment = json(result);
        assertThat(payment.get("status").stringValue()).isEqualTo("FAILED");
        assertThat(payment.get("failureCode").stringValue()).isEqualTo("INSUFFICIENT_FUNDS");
        REMOTE.verify(1, postRequestedFor(urlEqualTo(TRANSFERS)));
        // a rejection is not a failure of account-service: the circuit breaker did not count it
        assertThat(accountCircuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();

        Message message = eventFor(payment.get("id").stringValue());
        assertThat(message.getStringProperty(JmsHeaders.EVENT_TYPE)).isEqualTo("PaymentFailed");
    }

    @Test
    @DisplayName("account-service answers too slowly: read timeout, outcome unknown -> PENDING_VERIFICATION")
    void slowResponseLeadsToPendingVerification() throws Exception {
        // the test profile sets the read timeout to 500 ms
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(
                json(201, "{\"journalId\":\"" + UUID.randomUUID() + "\",\"status\":\"POSTED\"}").withFixedDelay(1500)));

        MvcResult result = pay(UUID.randomUUID(), "10.00");

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode payment = json(result);
        assertThat(payment.get("status").stringValue()).isEqualTo("PENDING_VERIFICATION");
        assertThat(statusInDatabase(payment.get("id").stringValue())).isEqualTo("PENDING_VERIFICATION");
        // no event yet: nothing is known
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM OUTBOX_EVENTS WHERE AGGREGATE_ID = ?",
                Integer.class, payment.get("id").stringValue())).isZero();
    }

    @Test
    @DisplayName("constant 503: the circuit opens, and the next payment is not even attempted")
    void constantFailuresOpenTheCircuit() throws Exception {
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(problem(503, "SERVICE_UNAVAILABLE")));

        // In the test profile the circuit breaker judges the last 6 calls and opens at 50 % failures.
        // Each payment makes 1 successful lookup of the source account and up to 3 failing transfer attempts.
        assertThat(json(pay(UUID.randomUUID(), "10.00")).get("status").stringValue()).isEqualTo("PENDING_VERIFICATION");
        assertThat(json(pay(UUID.randomUUID(), "10.00")).get("status").stringValue()).isEqualTo("PENDING_VERIFICATION");
        assertThat(accountCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int attemptsBeforeOpening = REMOTE.findAll(postRequestedFor(urlEqualTo(TRANSFERS))).size();
        assertThat(attemptsBeforeOpening).isBetween(3, 6);

        // circuit open: fail fast. The payment is refused with 503 and NO call reaches account-service.
        MvcResult whileOpen = pay(UUID.randomUUID(), "10.00");
        assertThat(whileOpen.getResponse().getStatus()).isEqualTo(503);
        assertThat(REMOTE.findAll(postRequestedFor(urlEqualTo(TRANSFERS)))).hasSize(attemptsBeforeOpening);
        assertThat(accountCircuitBreaker.getMetrics().getNumberOfNotPermittedCalls()).isPositive();

        mockMvc.perform(get("/actuator/circuitbreakers").with(tokenWith(UUID.randomUUID(), "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account-service.state", is("OPEN")));
        mockMvc.perform(get("/actuator/circuitbreakers").with(customer())).andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- idempotency

    @Test
    @DisplayName("the same key and body again: 200, Idempotent-Replayed, the SAME payment, no second transfer")
    void replayReturnsTheOriginalResponse() throws Exception {
        transfersSucceed();
        UUID key = UUID.randomUUID();

        MvcResult first = pay(key, "250.00");
        MvcResult second = pay(key, "250.00");
        MvcResult equivalent = pay(key, "250.0"); // same amount written differently: same canonical request

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(json(second)).isEqualTo(json(first));
        assertThat(equivalent.getResponse().getStatus()).isEqualTo(200);
        assertThat(paymentsOfUser()).isEqualTo(1);
        REMOTE.verify(1, postRequestedFor(urlEqualTo(TRANSFERS)));
    }

    @Test
    void sameKeyWithADifferentBody_is422() throws Exception {
        transfersSucceed();
        UUID key = UUID.randomUUID();
        pay(key, "250.00");

        MvcResult different = pay(key, "999.00");

        assertThat(different.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(different).get("errorCode").stringValue()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(paymentsOfUser()).isEqualTo(1);
    }

    @Test
    @DisplayName("10 identical requests at once: exactly one payment and one transfer call")
    void concurrentDuplicates_createOnePayment() throws Exception {
        // a slightly slow transfer keeps the first request busy while the others arrive
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(
                json(201, "{\"journalId\":\"" + UUID.randomUUID() + "\",\"status\":\"POSTED\"}").withFixedDelay(200)));
        UUID key = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return pay(key, "250.00").getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(60, TimeUnit.SECONDS));
            }
        }

        // one request did the work (201); the others were told "in progress" (409) or got the replay (200)
        assertThat(statuses).filteredOn(code -> code == 201).hasSize(1);
        assertThat(statuses).allMatch(code -> code == 201 || code == 409 || code == 200);
        assertThat(paymentsOfUser()).isEqualTo(1);
        REMOTE.verify(1, postRequestedFor(urlEqualTo(TRANSFERS)));
    }

    @Test
    void missingIdempotencyKey_is400_andThreeDecimals_is400() throws Exception {
        mockMvc.perform(post("/api/v1/payments").with(customer()).contentType(MediaType.APPLICATION_JSON).content(body("10.00")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("MISSING_HEADER")));

        MvcResult threeDecimals = pay(UUID.randomUUID(), "10.005");
        assertThat(threeDecimals.getResponse().getStatus()).isEqualTo(400);
        assertThat(paymentsOfUser()).isZero();
    }

    // ---------------------------------------------------------------- limits

    @Test
    @DisplayName("limits: single transfer max, daily limit, and the key is free again after a refusal")
    void limits() throws Exception {
        transfersSucceed();

        UUID key = UUID.randomUUID();
        MvcResult tooLarge = pay(key, "2000.01");
        assertThat(tooLarge.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(tooLarge).get("errorCode").stringValue()).isEqualTo("SINGLE_TRANSFER_LIMIT_EXCEEDED");
        // nothing was created, so the same key may be used for the corrected request
        assertThat(pay(key, "2000.00").getResponse().getStatus()).isEqualTo(201);

        assertThat(pay(UUID.randomUUID(), "2000.00").getResponse().getStatus()).isEqualTo(201);
        MvcResult overDaily = pay(UUID.randomUUID(), "1000.01");   // 4000 used + 1000.01 > 5000
        assertThat(overDaily.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(overDaily).get("errorCode").stringValue()).isEqualTo("DAILY_LIMIT_EXCEEDED");
        assertThat(pay(UUID.randomUUID(), "1000.00").getResponse().getStatus()).isEqualTo(201); // exactly the limit

        mockMvc.perform(get("/api/v1/payments/limits").with(customer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyLimit.amount", is("5000.00")))
                .andExpect(jsonPath("$.usedToday.amount", is("5000.00")))
                .andExpect(jsonPath("$.remaining.amount", is("0.00")));

        // "today" is the UTC day: tomorrow the limit is fresh
        clock.advance(Duration.ofDays(1));
        mockMvc.perform(get("/api/v1/payments/limits").with(customer()))
                .andExpect(jsonPath("$.usedToday.amount", is("0.00")));
    }

    @Test
    @DisplayName("a payment to the source account itself is refused before any call to move money")
    void selfTransferIsRefused() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/payments").with(customer())
                        .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                        .content(body("10.00").replace(DESTINATION_NUMBER, SOURCE_NUMBER)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(result).get("errorCode").stringValue()).isEqualTo("SELF_TRANSFER_NOT_ALLOWED");
        REMOTE.verify(0, postRequestedFor(urlEqualTo(TRANSFERS)));
    }

    @Test
    @DisplayName("limits can be changed at runtime: new property + refresh -> new limit, no restart")
    void limitIsRefreshedAtRuntime() throws Exception {
        try {
            // what "edit config-repo and POST /actuator/refresh" does: a changed property source, then a refresh
            environment.getPropertySources().addFirst(new MapPropertySource("changed-in-test",
                    Map.of("ledgerpay.limits.daily-amount", "9000.00")));
            contextRefresher.refresh();

            mockMvc.perform(get("/api/v1/payments/limits").with(customer()))
                    .andExpect(jsonPath("$.dailyLimit.amount", is("9000.00")));
        } finally {
            environment.getPropertySources().remove("changed-in-test");
            contextRefresher.refresh();
        }
        mockMvc.perform(get("/api/v1/payments/limits").with(customer()))
                .andExpect(jsonPath("$.dailyLimit.amount", is("5000.00")));
    }

    // ---------------------------------------------------------------- ownership and availability

    @Test
    void someoneElsesSourceAccount_is404_andNoPaymentIsCreated() throws Exception {
        accountBelongsTo(accountId, UUID.randomUUID());

        MvcResult result = pay(UUID.randomUUID(), "10.00");

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(result).get("errorCode").stringValue()).isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(paymentsOfUser()).isZero();
    }

    @Test
    void unknownSourceAccount_is404() throws Exception {
        REMOTE.stubFor(WireMock.get(urlPathMatching("/internal/v1/accounts/.*/owner")).willReturn(problem(404, "ACCOUNT_NOT_FOUND")));

        assertThat(pay(UUID.randomUUID(), "10.00").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("account-service down before anything started: 503, no payment, key not burned")
    void accountServiceDownBeforeStart_is503() throws Exception {
        REMOTE.stubFor(WireMock.get(urlPathMatching("/internal/v1/accounts/.*/owner")).willReturn(problem(503, "DOWN")));
        UUID key = UUID.randomUUID();

        MvcResult result = pay(key, "10.00");

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(result).get("errorCode").stringValue()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(paymentsOfUser()).isZero();

        // when it is back, the very same request (same key) goes through
        accountCircuitBreaker.reset();
        accountBelongsTo(accountId, userId);
        transfersSucceed();
        assertThat(pay(key, "10.00").getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void getAndList_showOnlyTheCallersPayments() throws Exception {
        transfersSucceed();
        String paymentId = json(pay(UUID.randomUUID(), "10.00")).get("id").stringValue();
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(problem(422, "INSUFFICIENT_FUNDS")));
        pay(UUID.randomUUID(), "20.00");

        mockMvc.perform(get("/api/v1/payments/{id}", paymentId).with(customer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status", is("COMPLETED")));
        mockMvc.perform(get("/api/v1/payments/{id}", paymentId).with(tokenWith(UUID.randomUUID(), "ROLE_CUSTOMER")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode", is("PAYMENT_NOT_FOUND")));

        mockMvc.perform(get("/api/v1/payments").with(customer()))
                .andExpect(jsonPath("$.totalElements", is(2)));
        mockMvc.perform(get("/api/v1/payments").param("status", "FAILED").with(customer()))
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].failureCode", is("INSUFFICIENT_FUNDS")));
        mockMvc.perform(get("/api/v1/payments").with(tokenWith(UUID.randomUUID(), "ROLE_CUSTOMER")))
                .andExpect(jsonPath("$.totalElements", is(0)));
        mockMvc.perform(get("/api/v1/payments")).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- unknown outcome recovery

    private String pendingPayment() throws Exception {
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(problem(503, "SERVICE_UNAVAILABLE")));
        JsonNode payment = json(pay(UUID.randomUUID(), "10.00"));
        assertThat(payment.get("status").stringValue()).isEqualTo("PENDING_VERIFICATION");
        accountCircuitBreaker.reset();
        return payment.get("id").stringValue();
    }

    @Test
    @DisplayName("verification job: the transfer DID happen -> the payment becomes COMPLETED")
    void verification_findsTheTransfer() throws Exception {
        String paymentId = pendingPayment();
        REMOTE.stubFor(WireMock.get(urlEqualTo(TRANSFERS + "/" + paymentId))
                .willReturn(json(200, "{\"journalId\":\"" + UUID.randomUUID() + "\",\"status\":\"POSTED\"}")));

        assertThat(verifier.verifyDuePayments()).as("not due yet: first check is 30 s after the payment").isZero();
        clock.advance(Duration.ofSeconds(31));
        verifier.verifyDuePayments();

        assertThat(statusInDatabase(paymentId)).isEqualTo("COMPLETED");
        assertThat(eventFor(paymentId).getStringProperty(JmsHeaders.EVENT_TYPE)).isEqualTo("PaymentCompleted");
        REMOTE.verify(getRequestedFor(urlEqualTo(TRANSFERS + "/" + paymentId))
                .withHeader("Authorization", matching("Bearer .+")));
    }

    @Test
    @DisplayName("verification job: not booked and older than 2 minutes -> the transfer is sent again, same reference")
    void verification_resendsTheTransfer() throws Exception {
        String paymentId = pendingPayment();
        REMOTE.stubFor(WireMock.get(urlEqualTo(TRANSFERS + "/" + paymentId)).willReturn(problem(404, "TRANSFER_NOT_FOUND")));

        clock.advance(Duration.ofSeconds(31));
        verifier.verifyDuePayments();
        assertThat(statusInDatabase(paymentId)).as("young payment: wait, do not resend").isEqualTo("PENDING_VERIFICATION");

        REMOTE.resetRequests();
        transfersSucceed();
        clock.advance(Duration.ofMinutes(2));
        verifier.verifyDuePayments();

        assertThat(statusInDatabase(paymentId)).isEqualTo("COMPLETED");
        REMOTE.verify(1, postRequestedFor(urlEqualTo(TRANSFERS))
                .withRequestBody(matchingJsonPath("$.reference", equalTo(paymentId))));
    }

    @Test
    @DisplayName("verification job: account-service says no on the resend -> FAILED with its reason")
    void verification_resendIsRejected() throws Exception {
        String paymentId = pendingPayment();
        REMOTE.stubFor(WireMock.get(urlEqualTo(TRANSFERS + "/" + paymentId)).willReturn(problem(404, "TRANSFER_NOT_FOUND")));
        REMOTE.stubFor(WireMock.post(urlEqualTo(TRANSFERS)).willReturn(problem(422, "ACCOUNT_NOT_ACTIVE")));

        clock.advance(Duration.ofMinutes(3));
        verifier.verifyDuePayments();

        assertThat(statusInDatabase(paymentId)).isEqualTo("FAILED");
        assertThat(jdbcTemplate.queryForObject("SELECT FAILURE_CODE FROM PAYMENTS WHERE PUBLIC_ID = ?", String.class,
                paymentId)).isEqualTo("ACCOUNT_NOT_ACTIVE");
    }

    @Test
    @DisplayName("verification job: still unknown after 5 looks -> FAILED(VERIFICATION_TIMEOUT)")
    void verification_givesUpAfterFiveAttempts() throws Exception {
        String paymentId = pendingPayment();
        // account-service stays unreachable for lookups as well
        REMOTE.stubFor(WireMock.get(urlEqualTo(TRANSFERS + "/" + paymentId)).willReturn(problem(503, "DOWN")));

        for (int look = 1; look <= 5; look++) {
            clock.advance(Duration.ofSeconds(31));
            accountCircuitBreaker.reset();
            verifier.verifyDuePayments();
        }

        assertThat(statusInDatabase(paymentId)).isEqualTo("FAILED");
        assertThat(jdbcTemplate.queryForObject("SELECT FAILURE_CODE FROM PAYMENTS WHERE PUBLIC_ID = ?", String.class,
                paymentId)).isEqualTo("VERIFICATION_TIMEOUT");
        assertThat(eventFor(paymentId).getStringProperty(JmsHeaders.EVENT_TYPE)).isEqualTo("PaymentFailed");
    }

    @Test
    void expiredIdempotencyKeys_areCleanedUp() throws Exception {
        transfersSucceed();
        pay(UUID.randomUUID(), "10.00");
        Integer before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM IDEMPOTENCY_KEYS WHERE USER_ID = ?",
                Integer.class, userId.toString());

        // nothing is old enough yet
        assertThat(idempotencyStore.deleteExpired(START.plus(Duration.ofHours(23)))).isZero();
        // a key expires 24 hours after it was created; this is what the hourly cleanup job calls
        int deleted = idempotencyStore.deleteExpired(START.plus(Duration.ofHours(25)));

        assertThat(before).isEqualTo(1);
        assertThat(deleted).isGreaterThanOrEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM IDEMPOTENCY_KEYS WHERE USER_ID = ?",
                Integer.class, userId.toString())).isZero();
    }
}
