package com.ledgerpay.payment.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.payment.config.PaymentProperties.IdempotencyProperties;
import com.ledgerpay.payment.domain.IdempotencyRecord;
import com.ledgerpay.payment.repository.IdempotencyRecordRepository;

/**
 * Database operations on idempotency keys. Each method is one short transaction; the decisions
 * are made in {@link IdempotencyService}, outside of them.
 */
@Service
public class IdempotencyStore {

    private final IdempotencyRecordRepository repository;
    private final IdempotencyProperties properties;
    private final Clock clock;

    public IdempotencyStore(IdempotencyRecordRepository repository, IdempotencyProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Inserts the IN_PROGRESS row. If another request already holds this key, the unique
     * constraint makes the INSERT fail and a DataIntegrityViolationException leaves this method -
     * the transaction is over by then, so the caller can safely read the existing row.
     *
     * @return the ID of the new row
     */
    @Transactional
    public Long insert(UUID userId, UUID key, String requestHash) {
        IdempotencyRecord record = IdempotencyRecord.start(userId, key, requestHash, clock.instant(), properties.timeToLive());
        return repository.saveAndFlush(record).getId();
    }

    @Transactional(readOnly = true)
    public Optional<IdempotencyRecord> find(UUID userId, UUID key) {
        return repository.findByUserIdAndIdempotencyKey(userId, key);
    }

    /**
     * Stores the response. MANDATORY: it must be part of the transaction that sets the payment's
     * final status, so "payment finished" and "response remembered" cannot come apart.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(Long recordId, int httpStatus, String body, UUID paymentId) {
        repository.findById(recordId).orElseThrow().complete(httpStatus, body, paymentId);
    }

    /** Frees a key whose request was refused before any payment existed, so the client may correct and resend. */
    @Transactional
    public void release(Long recordId) {
        repository.deleteById(recordId);
    }

    @Transactional
    public int deleteExpired(Instant now) {
        return repository.deleteExpired(now);
    }
}
