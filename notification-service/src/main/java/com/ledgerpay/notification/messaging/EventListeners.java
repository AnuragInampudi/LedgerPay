package com.ledgerpay.notification.messaging;

import org.springframework.jms.annotation.JmsListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.logging.MdcScope;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.JmsHeaders;
import com.ledgerpay.events.LedgerPayEvent;
import com.ledgerpay.notification.service.NotificationHandler;

/**
 * The entry points for messages - the JMS counterpart of a REST controller. Like a controller,
 * a listener only translates: take the message apart, call the service.
 *
 * <p>Three queues, one handler: the event type decides what happens, not the queue it came from.
 *
 * <p>Any exception thrown from these methods rolls the JMS session back, so the message is
 * delivered again (see {@link JmsConfig}).
 */
@Component
public class EventListeners {

    /** A standard JMS property the broker fills in: 1 on first delivery, 2 on the first redelivery, ... */
    private static final String DELIVERY_COUNT = "JMSXDeliveryCount";

    private final NotificationHandler handler;

    public EventListeners(NotificationHandler handler) {
        this.handler = handler;
    }

    @JmsListener(destination = Destinations.PAYMENT_EVENTS, containerFactory = JmsConfig.LISTENER_FACTORY)
    public void onPaymentEvent(LedgerPayEvent event,
                               @Header(name = JmsHeaders.CORRELATION_ID, required = false) String correlationId,
                               @Header(name = DELIVERY_COUNT, defaultValue = "1") int deliveryCount) {
        handle(event, correlationId, deliveryCount);
    }

    @JmsListener(destination = Destinations.USER_EVENTS, containerFactory = JmsConfig.LISTENER_FACTORY)
    public void onUserEvent(LedgerPayEvent event,
                            @Header(name = JmsHeaders.CORRELATION_ID, required = false) String correlationId,
                            @Header(name = DELIVERY_COUNT, defaultValue = "1") int deliveryCount) {
        handle(event, correlationId, deliveryCount);
    }

    @JmsListener(destination = Destinations.STATEMENT_EVENTS, containerFactory = JmsConfig.LISTENER_FACTORY)
    public void onStatementEvent(LedgerPayEvent event,
                                 @Header(name = JmsHeaders.CORRELATION_ID, required = false) String correlationId,
                                 @Header(name = DELIVERY_COUNT, defaultValue = "1") int deliveryCount) {
        handle(event, correlationId, deliveryCount);
    }

    /**
     * There is no HTTP request here, so no filter has filled the logging MDC. The listener does
     * it itself: the correlation ID that travelled with the message goes back into the MDC, and
     * the log lines of this service join the trail that started at the gateway.
     */
    private void handle(LedgerPayEvent event, String correlationId, int deliveryCount) {
        try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, correlationId)
                .and(MdcKeys.EVENT_ID, event.eventId().toString())) {
            handler.handle(event, deliveryCount);
        }
    }
}
