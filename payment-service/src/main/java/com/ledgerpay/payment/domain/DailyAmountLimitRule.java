package com.ledgerpay.payment.domain;

import java.math.BigDecimal;
import java.util.Optional;

/** What was already sent today plus this payment must not exceed the daily limit. */
public class DailyAmountLimitRule implements LimitRule {

    @Override
    public Optional<LimitViolation> check(LimitContext context) {
        BigDecimal limit = context.limits().dailyAmount();
        BigDecimal afterThisPayment = context.usedToday().amount().add(context.amount().amount());
        if (afterThisPayment.compareTo(limit) > 0) {
            BigDecimal remaining = limit.subtract(context.usedToday().amount()).max(BigDecimal.ZERO);
            return Optional.of(new LimitViolation("DAILY_LIMIT_EXCEEDED",
                    "Daily limit of %s %s exceeded. Remaining today: %s".formatted(
                            limit.toPlainString(), context.amount().currency().getCurrencyCode(), remaining.toPlainString())));
        }
        return Optional.empty();
    }
}
