package com.ledgerpay.payment.domain;

import java.util.Optional;

import com.ledgerpay.common.money.Money;

/**
 * One rule a payment must pass before any money moves.
 *
 * <p>This is the <strong>Strategy pattern</strong>: each rule is its own small class behind one
 * interface, and {@link LimitRules} runs whatever list of rules it is given. Adding a rule means
 * writing one new class and registering it - no existing rule and no if/else chain is touched.
 * That is the Open/Closed principle: open for extension, closed for modification.
 *
 * <p>It has a single abstract method, so a rule can also be written as a lambda.
 */
@FunctionalInterface
public interface LimitRule {

    /** Everything a rule may look at. */
    record LimitContext(Money amount, Money usedToday, LimitProperties limits, String sourceAccountNumber,
                        String destinationAccountNumber) {
    }

    /** Why a payment was refused: a stable code for clients and a sentence for people. */
    record LimitViolation(String errorCode, String message) {
    }

    /** Empty means "this rule has no objection". */
    Optional<LimitViolation> check(LimitContext context);
}
