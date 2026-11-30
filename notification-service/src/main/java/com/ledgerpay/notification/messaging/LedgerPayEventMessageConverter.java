package com.ledgerpay.notification.messaging;

import org.springframework.jms.support.converter.MessageConverter;

import com.ledgerpay.events.EventTypes;
import com.ledgerpay.events.JmsHeaders;
import com.ledgerpay.events.LedgerPayEvent;
import com.ledgerpay.notification.domain.PoisonMessageException;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a JMS message into one of our event records, so a listener method can simply declare a
 * {@code LedgerPayEvent} parameter.
 *
 * <p>The body is JSON; the JMS property {@code eventType} says which record it is. The type name
 * is looked up in a fixed list ({@link EventTypes}) - a class is never loaded from a name found
 * in a message, which would let the sender decide what code we run.
 *
 * <p>Everything that is wrong with the MESSAGE (not text, no type, unknown type, bad JSON) becomes
 * a {@link PoisonMessageException}: retrying cannot fix it.
 */
public class LedgerPayEventMessageConverter implements MessageConverter {

    private final JsonMapper jsonMapper;

    public LedgerPayEventMessageConverter(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public Object fromMessage(Message message) throws JMSException {
        if (!(message instanceof TextMessage textMessage)) {
            throw new PoisonMessageException("Expected a text message but got " + message.getClass().getSimpleName());
        }
        String eventType = message.getStringProperty(JmsHeaders.EVENT_TYPE);
        Class<? extends LedgerPayEvent> eventClass = EventTypes.classFor(eventType)
                .orElseThrow(() -> new PoisonMessageException("Unknown event type: " + eventType));
        try {
            LedgerPayEvent event = jsonMapper.readValue(textMessage.getText(), eventClass);
            if (event == null || event.eventId() == null) {
                throw new PoisonMessageException("Event without an eventId");
            }
            return event;
        } catch (JacksonException e) {
            // the body is not logged: it may contain personal data
            throw new PoisonMessageException("The body of the " + eventType + " event is not valid JSON for that type", e);
        }
    }

    /** This service only consumes. */
    @Override
    public Message toMessage(Object object, Session session) {
        throw new UnsupportedOperationException("notification-service does not send JMS messages");
    }
}
