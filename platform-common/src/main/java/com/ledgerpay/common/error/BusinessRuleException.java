package com.ledgerpay.common.error;

import org.springframework.http.HttpStatus;

/**
 * The request is well-formed but breaks a business rule, e.g. insufficient funds (HTTP 422).
 *
 * <p>400 means "I cannot read your request"; 422 means "I understood it, and the answer is no".
 */
public class BusinessRuleException extends LedgerPayException {

    public BusinessRuleException(String errorCode, String message) {
        super(errorCode, HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
