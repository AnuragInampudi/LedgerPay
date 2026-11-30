package com.ledgerpay.payment.messaging;

import java.time.Clock;

import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.payment.repository.OutboxEventRepository;
import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.events.LedgerPayEvent;

import tools.jackson.databind.json.JsonMapper;

/** Stores an event in the outbox table, as part of the caller's transaction. */
@Service
public class OutboxService {

    private final OutboxEventRepository repository;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public OutboxService(OutboxEventRepository repository, JsonMapper jsonMapper, Clock clock) {
        this.repository = repository;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    /**
     * {@code Propagation.MANDATORY} = "a transaction must already be running; if not, throw".
     * The whole point of the outbox is that the event is saved in the SAME transaction as the
     * business change. Called without one, it would save the event in a transaction of its own
     * and the guarantee would be gone silently - so we make that mistake impossible.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(LedgerPayEvent event, String destination, String aggregateType, String aggregateId) {
        OutboxEvent row = new OutboxEvent(
                event.eventId(),
                aggregateType,
                aggregateId,
                event.eventType(),
                destination,
                jsonMapper.writeValueAsString(event),
                // remember which request caused the event, so the consumer can log the same ID
                MDC.get(MdcKeys.CORRELATION_ID),
                event.occurredAt(),
                clock.instant());
        repository.save(row);
    }
}
