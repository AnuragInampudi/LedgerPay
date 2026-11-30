package com.ledgerpay.batch.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Turns the ledger entries of one account and one month into a {@link Statement}.
 * Pure calculation: no database, no clock - which is why it is easy to test.
 */
public final class StatementCalculator {

    private StatementCalculator() {
    }

    /**
     * @param balanceBeforePeriod the balance at the start of the month; only used when the month
     *                            has no entries (then opening = closing = this value)
     * @param lines               the entries of the month, oldest first
     */
    public static Statement calculate(AccountRef account, StatementPeriod period, BigDecimal balanceBeforePeriod,
                                      List<LedgerLine> lines) {
        if (lines.isEmpty()) {
            return new Statement(account, period, balanceBeforePeriod, balanceBeforePeriod,
                    BigDecimal.ZERO, BigDecimal.ZERO, lines);
        }

        // Each entry stores the balance AFTER it. Undo the first entry to get the balance before it.
        LedgerLine first = lines.getFirst();
        BigDecimal opening = first.balanceAfter().subtract(first.signedAmount());
        BigDecimal closing = lines.getLast().balanceAfter();

        // One pass over the entries: group them by direction and add up the amounts of each group.
        Map<Direction, BigDecimal> totals = lines.stream().collect(Collectors.groupingBy(
                LedgerLine::direction,
                Collectors.reducing(BigDecimal.ZERO, LedgerLine::amount, BigDecimal::add)));

        return new Statement(account, period, opening, closing,
                totals.getOrDefault(Direction.DEBIT, BigDecimal.ZERO),
                totals.getOrDefault(Direction.CREDIT, BigDecimal.ZERO),
                lines);
    }
}
