package com.ledgerpay.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.JmsHeaders;
import com.ledgerpay.events.LedgerPayEvent;
import com.ledgerpay.events.PaymentCompleted;
import com.ledgerpay.events.PaymentFailed;
import com.ledgerpay.events.StatementGenerated;
import com.ledgerpay.events.UserRegistered;
import com.ledgerpay.notification.support.IntegrationTestSupport;

import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * notification-service against real Oracle, ActiveMQ and Mailpit. The test plays the producers:
 * it puts messages on the queues exactly as the outbox publishers of the other services do, and
 * then looks at what arrived - in the database, in the mail inbox and in the dead-letter queues.
 *
 * <p>Everything here is asynchronous, so assertions wait with Awaitility until a condition holds.
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotificationFlowIT extends IntegrationTestSupport {

    private static final Duration PATIENCE = Duration.ofSeconds(30);

    @Autowired
    private JmsTemplate jmsTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private MockMvc mockMvc;

    private final HttpClient http = HttpClient.newHttpClient();

    // ---------------------------------------------------------------- helpers

    /** Sends an event the way OutboxPublisher does: JSON body plus the standard properties. */
    private void publish(String queue, LedgerPayEvent event) {
        sendRaw(queue, jsonMapper.writeValueAsString(event), event.eventType(), event.eventId().toString());
    }

    private void sendRaw(String queue, String body, String eventType, String eventId) {
        jmsTemplate.send(queue, session -> {
            TextMessage message = session.createTextMessage(body);
            if (eventType != null) {
                message.setStringProperty(JmsHeaders.EVENT_TYPE, eventType);
            }
            message.setStringProperty(JmsHeaders.EVENT_ID, eventId);
            message.setIntProperty(JmsHeaders.EVENT_VERSION, 1);
            message.setStringProperty(JmsHeaders.CORRELATION_ID, "corr-" + eventId);
            return message;
        });
    }

    /** Registers a user and waits until notification-service knows the contact details. */
    private UserRegistered registeredUser() {
        UUID userId = UUID.randomUUID();
        UserRegistered event = new UserRegistered(UUID.randomUUID(), userId, "user-" + userId + "@example.com",
                "Sai Example", Instant.parse("2026-12-01T10:00:00Z"));
        publish(Destinations.USER_EVENTS, event);
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsFor(event.eventId())).isEqualTo(1));
        return event;
    }

    private int notificationsFor(UUID eventId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATIONS WHERE EVENT_ID = ?", Integer.class,
                eventId.toString());
    }

    /** The mails Mailpit holds for one recipient, read through its HTTP API. */
    private JsonNode inboxOf(String address) throws Exception {
        String query = URLEncoder.encode("to:" + address, StandardCharsets.UTF_8);
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(mailpitApi() + "/api/v1/search?query=" + query)).build(),
                HttpResponse.BodyHandlers.ofString());
        return jsonMapper.readTree(response.body()).get("messages");
    }

    private String bodyOfFirstMail(JsonNode inbox) throws Exception {
        String id = inbox.get(0).get("ID").stringValue();
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(mailpitApi() + "/api/v1/message/" + id)).build(),
                HttpResponse.BodyHandlers.ofString());
        return jsonMapper.readTree(response.body()).get("Text").stringValue();
    }

    private static RequestPostProcessor tokenOf(UUID userId, String authority) {
        List<GrantedAuthority> granted = List.of(new SimpleGrantedAuthority(authority));
        return jwt().jwt(token -> token.subject(userId.toString())).authorities(granted);
    }

    private Message fromDeadLetterQueue(String queue, String eventId) {
        jmsTemplate.setReceiveTimeout(PATIENCE.toMillis());
        return jmsTemplate.receiveSelected(Destinations.deadLetterQueueOf(queue), JmsHeaders.EVENT_ID + " = '" + eventId + "'");
    }

    // ---------------------------------------------------------------- happy paths

    @Test
    @DisplayName("UserRegistered: contact stored, welcome mail sent, history row with a MASKED recipient")
    void userRegistered() throws Exception {
        UserRegistered user = registeredUser();

        assertThat(jdbcTemplate.queryForObject("SELECT EMAIL FROM USER_CONTACTS WHERE USER_ID = ?", String.class,
                user.userId().toString())).isEqualTo(user.email());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM PROCESSED_MESSAGES WHERE EVENT_ID = ?",
                Integer.class, user.eventId().toString())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT RECIPIENT_MASKED FROM NOTIFICATIONS WHERE EVENT_ID = ?",
                String.class, user.eventId().toString())).isEqualTo("u**@example.com");

        JsonNode inbox = inboxOf(user.email());
        assertThat(inbox).hasSize(1);
        assertThat(inbox.get(0).get("Subject").stringValue()).isEqualTo("Welcome to LedgerPay");
        assertThat(inbox.get(0).get("From").get("Address").stringValue()).isEqualTo("no-reply@ledgerpay.dev");
        assertThat(bodyOfFirstMail(inbox)).contains("Hello Sai Example");
    }

    @Test
    @DisplayName("PaymentCompleted: the payer gets a mail with amount and masked accounts")
    void paymentCompleted() throws Exception {
        UserRegistered user = registeredUser();
        PaymentCompleted event = new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), user.userId(),
                "********1236", "********1235", "250.00", "USD", Instant.now());

        publish(Destinations.PAYMENT_EVENTS, event);

        await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsFor(event.eventId())).isEqualTo(1));
        JsonNode inbox = inboxOf(user.email());
        assertThat(inbox).hasSize(2); // welcome + payment
        JsonNode paymentMail = "Welcome to LedgerPay".equals(inbox.get(0).get("Subject").stringValue()) ? inbox.get(1) : inbox.get(0);
        assertThat(paymentMail.get("Subject").stringValue()).isEqualTo("Payment of 250.00 USD completed");

        // the history endpoint shows it to its owner only
        mockMvc.perform(get("/api/v1/notifications").with(tokenOf(user.userId(), "ROLE_CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content[0].template", is("PAYMENT_COMPLETED")))
                .andExpect(jsonPath("$.content[0].status", is("SENT")))
                .andExpect(jsonPath("$.content[0].recipient", is("u**@example.com")));
        mockMvc.perform(get("/api/v1/notifications").with(tokenOf(UUID.randomUUID(), "ROLE_CUSTOMER")))
                .andExpect(jsonPath("$.totalElements", is(0)));
        mockMvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
    }

    @Test
    void paymentFailed_andStatementGenerated_areMailedToo() throws Exception {
        UserRegistered user = registeredUser();
        PaymentFailed failed = new PaymentFailed(UUID.randomUUID(), UUID.randomUUID(), user.userId(), "99.00", "USD",
                "INSUFFICIENT_FUNDS", Instant.now());
        StatementGenerated statement = new StatementGenerated(UUID.randomUUID(), user.userId(), "********1236",
                "2026-11", "1750.00", "USD", Instant.now());

        publish(Destinations.PAYMENT_EVENTS, failed);
        publish(Destinations.STATEMENT_EVENTS, statement);

        await().atMost(PATIENCE).untilAsserted(() -> {
            assertThat(notificationsFor(failed.eventId())).isEqualTo(1);
            assertThat(notificationsFor(statement.eventId())).isEqualTo(1);
        });
        List<String> subjects = inboxOf(user.email()).valueStream().map(mail -> mail.get("Subject").stringValue()).toList();
        assertThat(subjects).contains("Payment of 99.00 USD failed", "Your LedgerPay statement for 2026-11");
    }

    // ---------------------------------------------------------------- at-least-once delivery

    @Test
    @DisplayName("the same event delivered twice is processed once: one history row, one mail")
    void duplicateEvent_isProcessedOnce() throws Exception {
        UserRegistered user = registeredUser();
        PaymentCompleted event = new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), user.userId(),
                "********1236", "********1235", "10.00", "USD", Instant.now());
        PaymentCompleted later = new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), user.userId(),
                "********1236", "********1235", "11.00", "USD", Instant.now());

        publish(Destinations.PAYMENT_EVENTS, event);
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsFor(event.eventId())).isEqualTo(1));
        publish(Destinations.PAYMENT_EVENTS, event);   // the duplicate
        publish(Destinations.PAYMENT_EVENTS, later);   // a marker: once it is handled, the duplicate was handled too
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsFor(later.eventId())).isEqualTo(1));

        assertThat(notificationsFor(event.eventId())).isEqualTo(1);
        long mailsForTenDollars = inboxOf(user.email()).valueStream()
                .filter(mail -> mail.get("Subject").stringValue().equals("Payment of 10.00 USD completed")).count();
        assertThat(mailsForTenDollars).isEqualTo(1);
    }

    // ---------------------------------------------------------------- failures

    @Test
    @DisplayName("a poison message (broken JSON) ends in DLQ.payment.events after the redeliveries")
    void poisonMessage_goesToTheDeadLetterQueue() throws Exception {
        String eventId = UUID.randomUUID().toString();

        sendRaw(Destinations.PAYMENT_EVENTS, "{ this is not json", "PaymentCompleted", eventId);

        Message dead = fromDeadLetterQueue(Destinations.PAYMENT_EVENTS, eventId);
        assertThat(dead).as("message in DLQ.payment.events").isNotNull();
        assertThat(((TextMessage) dead).getText()).isEqualTo("{ this is not json");
        // The broker notes WHY it gave up on the message: the consumer used up its redeliveries
        // (1 first delivery + 3 redeliveries). The delivery counter itself starts again at 1 for
        // the copy in the dead-letter queue, so it cannot be asserted here.
        assertThat(dead.getStringProperty("dlqDeliveryFailureCause")).contains("Delivery[4] exceeds redelivery policy limit");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM NOTIFICATIONS WHERE EVENT_ID = ?", Integer.class,
                eventId)).isZero();
    }

    @Test
    void unknownEventType_goesToTheDeadLetterQueue() {
        String eventId = UUID.randomUUID().toString();

        sendRaw(Destinations.USER_EVENTS, "{}", "SomethingNobodyKnows", eventId);

        assertThat(fromDeadLetterQueue(Destinations.USER_EVENTS, eventId)).isNotNull();
    }

    @Test
    @DisplayName("an event for a user we have no contact for is retried, then dead-lettered - and the queue keeps working")
    void unknownRecipient_isDeadLettered_withoutBlockingTheQueue() {
        PaymentCompleted orphan = new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "********1236", "********1235", "5.00", "USD", Instant.now());
        publish(Destinations.PAYMENT_EVENTS, orphan);

        // a healthy event sent right behind it is still delivered
        UserRegistered user = registeredUser();
        PaymentCompleted healthy = new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), user.userId(),
                "********1236", "********1235", "6.00", "USD", Instant.now());
        publish(Destinations.PAYMENT_EVENTS, healthy);
        await().atMost(PATIENCE).untilAsserted(() -> assertThat(notificationsFor(healthy.eventId())).isEqualTo(1));

        assertThat(fromDeadLetterQueue(Destinations.PAYMENT_EVENTS, orphan.eventId().toString())).isNotNull();
        assertThat(notificationsFor(orphan.eventId())).isZero();
    }

    @Test
    void failedNotifications_areForAdministratorsOnly() throws Exception {
        mockMvc.perform(get("/api/v1/admin/notifications/failed").with(tokenOf(UUID.randomUUID(), "ROLE_CUSTOMER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/notifications/failed").with(tokenOf(UUID.randomUUID(), "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());
    }
}
