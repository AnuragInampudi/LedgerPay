package com.ledgerpay.common.error;

import java.util.Objects;

import org.springframework.http.HttpStatus;

/**
 * Base class of every business error in LedgerPay.
 *
 * <p>An exception carries the three things the API error response needs: a stable machine-readable
 * {@code errorCode} (clients switch on it), the HTTP status, and a human-readable message.
 * {@code GlobalExceptionHandler} turns any subclass into an RFC 9457 {@code ProblemDetail}.
 *
 * <p>It is unchecked (extends {@link RuntimeException}) for two reasons: callers are not forced to
 * write try/catch for errors they cannot fix, and Spring rolls a transaction back on unchecked
 * exceptions by default.
 */
public abstract class LedgerPayException extends RuntimeException {

    private final String errorCode;
    private final HttpStatus status;

    protected LedgerPayException(String errorCode, HttpStatus status, String message) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.status = Objects.requireNonNull(status, "status");
    }

    /** Stable identifier such as {@code INSUFFICIENT_FUNDS}; never translated, never reworded. */
    public String getErrorCode() {
        return errorCode;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
