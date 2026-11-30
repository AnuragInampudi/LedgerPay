package com.ledgerpay.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class EventContractsTest {

    private static final UUID EVENT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PAYMENT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID USER_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-01T10:15:30Z");

    /** A plain mapper with default settings, like the one Spring Boot provides. */
    private final JsonMapper mapper = JsonMapper.builder().build();

    static List<LedgerPayEvent> oneOfEachEvent() {
        return List.of(
                new PaymentCompleted(EVENT_ID, PAYMENT_ID, USER_ID, "********1234", "********5678", "250.00", "USD", OCCURRED_AT),
                new PaymentFailed(EVENT_ID, PAYMENT_ID, USER_ID, "250.00", "USD", "INSUFFICIENT_FUNDS", OCCURRED_AT),
                new StatementGenerated(EVENT_ID, USER_ID, "********1234", "2026-11", "1750.00", "USD", OCCURRED_AT),
                new UserRegistered(EVENT_ID, USER_ID, "sai@example.com", "Sai Example", OCCURRED_AT));
    }

    @ParameterizedTest
    @MethodSource("oneOfEachEvent")
    @DisplayName("every event survives JSON serialization unchanged")
    void roundTrip_everyEvent(LedgerPayEvent event) {
        String json = mapper.writeValueAsString(event);

        LedgerPayEvent copy = mapper.readValue(json, event.getClass());

        assertThat(copy).isEqualTo(event);
    }

    @Test
    void json_usesIsoTimestampsAndStringAmounts() {
        JsonNode json = mapper.readTree(mapper.writeValueAsString(oneOfEachEvent().get(0)));

        assertThat(json.get("occurredAt").isString()).isTrue();
        assertThat(json.get("occurredAt").stringValue()).isEqualTo("2026-12-01T10:15:30Z");
        assertThat(json.get("amount").isString()).isTrue();
        assertThat(json.get("eventId").stringValue()).isEqualTo(EVENT_ID.toString());
    }

    @Test
    @DisplayName("the body does not repeat eventType: it travels as a JMS property")
    void json_doesNotContainEventType() {
        JsonNode json = mapper.readTree(mapper.writeValueAsString(oneOfEachEvent().get(0)));

        assertThat(json.has("eventType")).isFalse();
    }

    @Test
    @DisplayName("a field added by a newer producer is ignored by an older consumer")
    void deserialize_unknownField_isIgnored() {
        String json = """
                {"eventId":"11111111-1111-1111-1111-111111111111",
                 "userId":"33333333-3333-3333-3333-333333333333",
                 "email":"sai@example.com","fullName":"Sai Example",
                 "occurredAt":"2026-12-01T10:15:30Z",
                 "addedInVersionTwo":"something new"}
                """;

        UserRegistered event = mapper.readValue(json, UserRegistered.class);

        assertThat(event.email()).isEqualTo("sai@example.com");
        assertThat(event.occurredAt()).isEqualTo(OCCURRED_AT);
    }

    @ParameterizedTest
    @MethodSource("oneOfEachEvent")
    void eventType_isTheSimpleClassName(LedgerPayEvent event) {
        assertThat(event.eventType()).isEqualTo(event.getClass().getSimpleName());
    }

    @Test
    @DisplayName("every event permitted by the sealed interface can be looked up by its type name")
    void classFor_coversEveryPermittedEvent() {
        // getPermittedSubclasses reads the "permits" list at runtime: adding an event without
        // adding it to EventTypes makes this test fail.
        Class<?>[] permitted = LedgerPayEvent.class.getPermittedSubclasses();

        assertThat(permitted).hasSize(4);
        for (Class<?> eventClass : permitted) {
            assertThat(EventTypes.classFor(eventClass.getSimpleName())).contains(eventClass.asSubclass(LedgerPayEvent.class));
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "paymentcompleted", "java.lang.Runtime", "SomethingElse"})
    void classFor_unknownType_isEmpty(String eventType) {
        assertThat(EventTypes.classFor(eventType)).isEmpty();
    }

    @Test
    @DisplayName("a switch over the sealed interface needs no default branch")
    void sealedInterface_allowsExhaustiveSwitch() {
        for (LedgerPayEvent event : oneOfEachEvent()) {
            String queue = switch (event) {
                case PaymentCompleted e -> Destinations.PAYMENT_EVENTS;
                case PaymentFailed e -> Destinations.PAYMENT_EVENTS;
                case StatementGenerated e -> Destinations.STATEMENT_EVENTS;
                case UserRegistered e -> Destinations.USER_EVENTS;
            };
            assertThat(queue).endsWith(".events");
        }
    }

    @Test
    void destinations_andDeadLetterNames() {
        assertThat(Destinations.PAYMENT_EVENTS).isEqualTo("payment.events");
        assertThat(Destinations.STATEMENT_EVENTS).isEqualTo("statement.events");
        assertThat(Destinations.USER_EVENTS).isEqualTo("user.events");
        assertThat(Destinations.deadLetterQueueOf(Destinations.PAYMENT_EVENTS)).isEqualTo("DLQ.payment.events");
    }

    @Test
    void jmsHeaderNames_matchTheSpec() {
        assertThat(List.of(JmsHeaders.EVENT_ID, JmsHeaders.EVENT_TYPE, JmsHeaders.EVENT_VERSION,
                JmsHeaders.CORRELATION_ID, JmsHeaders.OCCURRED_AT))
                .containsExactly("eventId", "eventType", "eventVersion", "correlationId", "occurredAt");
        assertThat(JmsHeaders.CURRENT_EVENT_VERSION).isEqualTo(1);
    }
}
