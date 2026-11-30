package com.ledgerpay.common;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.MDC;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.error.NotFoundException;
import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.money.Money;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Endpoints that each trigger one kind of error, so the tests can check how it is reported. */
@RestController
@RequestMapping("/test")
class TestController {

    record TransferRequest(@NotNull Money amount, @NotBlank String description) {
    }

    record Limits(@Min(1) int size) {
    }

    private final Validator validator;

    TestController(Validator validator) {
        this.validator = validator;
    }

    @GetMapping("/mdc")
    Map<String, String> mdc() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("correlationId", MDC.get(MdcKeys.CORRELATION_ID));
        values.put("userId", MDC.get(MdcKeys.USER_ID));
        return values;
    }

    @GetMapping("/money")
    Money money() {
        return Money.of("125.5", "USD");
    }

    @PostMapping("/transfers")
    TransferRequest transfer(@Valid @RequestBody TransferRequest request) {
        return request;
    }

    @GetMapping("/business-rule")
    void businessRule() {
        throw new BusinessRuleException("INSUFFICIENT_FUNDS", "Account ********1234 has insufficient funds for this transfer");
    }

    @GetMapping("/not-found")
    void notFound() {
        throw new NotFoundException("Account not found");
    }

    @GetMapping("/conflict")
    void conflict() {
        throw new ConflictException("EMAIL_ALREADY_REGISTERED", "This e-mail is already registered");
    }

    @GetMapping("/optimistic-lock")
    void optimisticLock() {
        throw new OptimisticLockingFailureException("row was updated by another transaction");
    }

    @GetMapping("/access-denied")
    void accessDenied() {
        throw new AccessDeniedException("secret reason that must not leak");
    }

    @GetMapping("/unauthenticated")
    void unauthenticated() {
        throw new BadCredentialsException("secret reason that must not leak");
    }

    @GetMapping("/constraint")
    void constraint(@RequestParam int size) {
        // What method validation does behind @Validated: validate, then throw if anything is wrong.
        var violations = validator.validate(new Limits(size));
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
    }

    @GetMapping("/header")
    String header(@RequestHeader("Idempotency-Key") String key) {
        return key;
    }

    @GetMapping("/items/{id}")
    long item(@PathVariable long id) {
        return id;
    }

    @GetMapping("/boom")
    void boom() {
        throw new IllegalStateException("database password is hunter2");
    }
}
