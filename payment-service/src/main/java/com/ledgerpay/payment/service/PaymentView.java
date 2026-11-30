package com.ledgerpay.payment.service;

import java.time.Instant;
import java.util.UUID;

import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.common.money.Money;
import com.ledgerpay.payment.domain.Payment;

/**
 * A payment as the API shows it. Built from the entity inside a transaction, so the entity
 * itself never leaves the service layer. Account numbers are masked.
 *
 * <p>This record is also what is stored (as JSON) with the Idempotency-Key and sent again on a replay.
 */
public record PaymentView(UUID id, String status, UUID sourceAccountId, String sourceAccountMasked,
                          String destinationAccountMasked, Money amount, String description,
                          String failureCode, String failureReason, Instant createdAt) {

    public static PaymentView of(Payment payment) {
        return new PaymentView(payment.getPublicId(), payment.getStatus().name(), payment.getSourceAccountId(),
                payment.getSourceAccountMasked(), Masking.accountNumber(payment.getDestinationAccountNumber()),
                payment.amount(), payment.getDescription(), payment.getFailureCode(), payment.getFailureReason(),
                payment.getCreatedAt());
    }
}
