package com.ledgerpay.payment.service;

import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.payment.domain.IdempotencyRecord;

/**
 * Decides what an incoming Idempotency-Key means.
 *
 * <pre>
 * key never seen                      -> Started: go ahead, you own this key
 * key seen, same request, finished    -> Replay:  here is the response we sent the first time
 * key seen, same request, still busy  -> 409 REQUEST_IN_PROGRESS
 * key seen, DIFFERENT request         -> 422 IDEMPOTENCY_KEY_REUSED
 * </pre>
 *
 * <p>The "lock" is the unique constraint on (user, key). Two identical requests arriving at the
 * same instant both try to INSERT; the database lets exactly one succeed. No Java lock could do
 * that across several instances of this service.
 */
@Service
public class IdempotencyService {

    /** Result of {@link #begin}: sealed, so the caller handles both cases or does not compile. */
    public sealed interface Begin {

        /** This request owns the key. {@code recordId} is passed along to be completed later. */
        record Started(Long recordId) implements Begin {
        }

        /** The key was used before for the same request, and that request has finished. */
        record Replay(int status, String body) implements Begin {
        }
    }

    private final IdempotencyStore store;

    public IdempotencyService(IdempotencyStore store) {
        this.store = store;
    }

    public Begin begin(UUID userId, UUID key, String requestHash) {
        try {
            return new Begin.Started(store.insert(userId, key, requestHash));
        } catch (DataIntegrityViolationException keyAlreadyTaken) {
            IdempotencyRecord existing = store.find(userId, key)
                    // the row vanished between our INSERT and this read (expired and cleaned up): rare; report the original problem
                    .orElseThrow(() -> keyAlreadyTaken);

            if (!existing.matches(requestHash)) {
                throw new BusinessRuleException("IDEMPOTENCY_KEY_REUSED",
                        "This Idempotency-Key was already used for a different request");
            }
            if (!existing.isCompleted()) {
                throw new ConflictException("REQUEST_IN_PROGRESS",
                        "A request with this Idempotency-Key is still being processed");
            }
            return new Begin.Replay(existing.getResponseStatus(), existing.getResponseBody());
        }
    }

    public void release(Long recordId) {
        store.release(recordId);
    }
}
