package com.ledgerpay.common.error;

import org.springframework.http.HttpStatus;

/** The request is valid but clashes with the current state, e.g. a duplicate e-mail (HTTP 409). */
public class ConflictException extends LedgerPayException {

    public ConflictException(String errorCode, String message) {
        super(errorCode, HttpStatus.CONFLICT, message);
    }
}
