package com.ledgerpay.payment.domain;

import java.math.BigDecimal;
import java.util.Optional;

/** One payment must not be larger than the single-transfer maximum. */
public class SingleTransferMaxRule implements LimitRule {

    @Override
    public Optional<LimitViolation> check(LimitContext context) {
        BigDecimal max = context.limits().singleTransferMax();
        if (context.amount().amount().compareTo(max) > 0) {
            return Optional.of(new LimitViolation("SINGLE_TRANSFER_LIMIT_EXCEEDED",
                    "A single payment may be at most %s %s".formatted(
                            max.toPlainString(), context.amount().currency().getCurrencyCode())));
        }
        return Optional.empty();
    }
}
