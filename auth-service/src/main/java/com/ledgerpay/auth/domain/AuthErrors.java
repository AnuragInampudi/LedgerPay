package com.ledgerpay.auth.domain;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;

import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.error.LedgerPayException;
import com.ledgerpay.common.error.NotFoundException;

/**
 * The business errors of auth-service, kept together because each is only a few lines.
 * Every one becomes a ProblemDetail response through {@code GlobalExceptionHandler}.
 */
public final class AuthErrors {

    private AuthErrors() {
        // holder for the nested exception classes
    }

    /**
     * Wrong e-mail OR wrong password. One message for both on purpose: telling "unknown e-mail"
     * apart from "wrong password" would let an attacker find out which e-mails have accounts.
     */
    public static class InvalidCredentialsException extends LedgerPayException {
        public InvalidCredentialsException() {
            super("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED, "E-mail or password is incorrect");
        }
    }

    /** Too many failed logins. 423 "Locked" tells the client that retrying now is pointless. */
    public static class AccountLockedException extends LedgerPayException {
        public AccountLockedException(Instant lockedUntil) {
            super("ACCOUNT_LOCKED", HttpStatus.LOCKED,
                    "Too many failed login attempts. The account is locked until " + lockedUntil);
        }
    }

    public static class AccountDisabledException extends LedgerPayException {
        public AccountDisabledException() {
            super("ACCOUNT_DISABLED", HttpStatus.FORBIDDEN, "This account has been disabled");
        }
    }

    public static class EmailAlreadyRegisteredException extends ConflictException {
        public EmailAlreadyRegisteredException() {
            // the address is not repeated in the message: error messages end up in logs
            super("EMAIL_ALREADY_REGISTERED", "An account with this e-mail address already exists");
        }
    }

    public static class UserNotFoundException extends NotFoundException {
        public UserNotFoundException(UUID userId) {
            super("USER_NOT_FOUND", "User " + userId + " does not exist");
        }
    }
}
