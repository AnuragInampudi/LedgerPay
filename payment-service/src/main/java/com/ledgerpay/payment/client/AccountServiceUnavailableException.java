package com.ledgerpay.payment.client;

/**
 * account-service answered with a 5xx: it could not process the request. We do not know whether
 * anything happened on its side. Retried (the call is idempotent) and counted by the circuit breaker.
 */
public class AccountServiceUnavailableException extends RuntimeException {

    public AccountServiceUnavailableException(String message) {
        super(message);
    }
}
