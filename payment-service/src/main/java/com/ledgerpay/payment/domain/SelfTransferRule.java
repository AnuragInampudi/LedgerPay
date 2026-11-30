package com.ledgerpay.payment.domain;

import java.util.Optional;

/** Paying from an account to the very same account makes no sense and is refused. */
public class SelfTransferRule implements LimitRule {

    @Override
    public Optional<LimitViolation> check(LimitContext context) {
        if (context.sourceAccountNumber().equals(context.destinationAccountNumber())) {
            return Optional.of(new LimitViolation("SELF_TRANSFER_NOT_ALLOWED",
                    "Source and destination must be different accounts"));
        }
        return Optional.empty();
    }
}
