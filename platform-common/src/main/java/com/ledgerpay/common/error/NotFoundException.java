package com.ledgerpay.common.error;

import org.springframework.http.HttpStatus;

/**
 * The resource does not exist, or the caller is not allowed to know it exists (HTTP 404).
 *
 * <p>LedgerPay answers 404, not 403, for another customer's account so that an attacker cannot
 * find out which account IDs are real.
 */
public class NotFoundException extends LedgerPayException {

    public NotFoundException(String message) {
        this("NOT_FOUND", message);
    }

    public NotFoundException(String errorCode, String message) {
        super(errorCode, HttpStatus.NOT_FOUND, message);
    }
}
