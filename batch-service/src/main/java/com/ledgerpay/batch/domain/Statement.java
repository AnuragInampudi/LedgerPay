package com.ledgerpay.batch.domain;

import java.math.BigDecimal;
import java.util.List;

/** The statement of one account for one month: the summary numbers and the lines behind them. */
public record Statement(AccountRef account, StatementPeriod period, BigDecimal openingBalance,
                        BigDecimal closingBalance, BigDecimal totalDebits, BigDecimal totalCredits,
                        List<LedgerLine> lines) {

    public Statement {
        lines = List.copyOf(lines); // the record keeps its own copy; the caller cannot change it later
    }

    public int entryCount() {
        return lines.size();
    }
}
