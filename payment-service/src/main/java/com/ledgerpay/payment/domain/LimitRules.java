package com.ledgerpay.payment.domain;

import java.util.List;
import java.util.Optional;

import com.ledgerpay.payment.domain.LimitRule.LimitContext;
import com.ledgerpay.payment.domain.LimitRule.LimitViolation;

/** Runs the rules in order and reports the first objection. It does not know which rules exist. */
public class LimitRules {

    private final List<LimitRule> rules;

    public LimitRules(List<LimitRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public Optional<LimitViolation> firstViolation(LimitContext context) {
        return rules.stream()
                .map(rule -> rule.check(context))
                .flatMap(Optional::stream)   // drop the empty answers
                .findFirst();                // lazy: later rules are not even evaluated
    }
}
