package com.ledgerpay.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.ledgerpay.batch.domain.AccountRef;
import com.ledgerpay.batch.domain.BalanceCheck;
import com.ledgerpay.batch.domain.BalanceSnapshot;
import com.ledgerpay.batch.domain.Direction;
import com.ledgerpay.batch.domain.Discrepancy;
import com.ledgerpay.batch.domain.IdRange;
import com.ledgerpay.batch.domain.JobParameterRules;
import com.ledgerpay.batch.domain.LedgerLine;
import com.ledgerpay.batch.domain.Statement;
import com.ledgerpay.batch.domain.StatementCalculator;
import com.ledgerpay.batch.domain.StatementPeriod;

/** The calculations of batch-service: pure Java, no Spring, no database. */
class BatchDomainTest {

    private static final AccountRef ACCOUNT =
            new AccountRef(7, "0b0e7a52-0000-4000-8000-000000000007", "100000001236", "user-1", "USD");
    private static final StatementPeriod OCTOBER = StatementPeriod.parse("2026-10");

    private static BigDecimal amount(String text) {
        return new BigDecimal(text);
    }

    private static LedgerLine line(String day, Direction direction, String amount, String balanceAfter) {
        return new LedgerLine(Instant.parse("2026-10-" + day + "T10:00:00Z"), direction, amount(amount),
                amount(balanceAfter), "TRANSFER", "test");
    }

    @Nested
    @DisplayName("StatementCalculator")
    class Statements {

        @Test
        @DisplayName("opening = balance before the first entry; closing = balance after the last; totals per direction")
        void monthWithEntries() {
            List<LedgerLine> lines = List.of(
                    line("03", Direction.CREDIT, "1000.00", "1500.00"),
                    line("10", Direction.DEBIT, "200.00", "1300.00"),
                    line("20", Direction.CREDIT, "50.00", "1350.00"));

            Statement statement = StatementCalculator.calculate(ACCOUNT, OCTOBER, amount("999"), lines);

            assertThat(statement.openingBalance()).isEqualByComparingTo("500.00");
            assertThat(statement.closingBalance()).isEqualByComparingTo("1350.00");
            assertThat(statement.totalCredits()).isEqualByComparingTo("1050.00");
            assertThat(statement.totalDebits()).isEqualByComparingTo("200.00");
            assertThat(statement.entryCount()).isEqualTo(3);
            // the books must close: opening + credits - debits = closing
            assertThat(statement.openingBalance().add(statement.totalCredits()).subtract(statement.totalDebits()))
                    .isEqualByComparingTo(statement.closingBalance());
        }

        @Test
        void monthThatStartsWithADebit_addsItBackForTheOpeningBalance() {
            Statement statement = StatementCalculator.calculate(ACCOUNT, OCTOBER, BigDecimal.ZERO,
                    List.of(line("05", Direction.DEBIT, "30.00", "70.00")));

            assertThat(statement.openingBalance()).isEqualByComparingTo("100.00");
            assertThat(statement.totalCredits()).isEqualByComparingTo("0");
            assertThat(statement.totalDebits()).isEqualByComparingTo("30.00");
        }

        @Test
        void monthWithoutEntries_carriesTheBalanceOver() {
            Statement statement = StatementCalculator.calculate(ACCOUNT, OCTOBER, amount("420.00"), List.of());

            assertThat(statement.openingBalance()).isEqualByComparingTo("420.00");
            assertThat(statement.closingBalance()).isEqualByComparingTo("420.00");
            assertThat(statement.totalDebits()).isEqualByComparingTo("0");
            assertThat(statement.totalCredits()).isEqualByComparingTo("0");
            assertThat(statement.entryCount()).isZero();
        }

        @Test
        void statementKeepsItsOwnCopyOfTheLines() {
            List<LedgerLine> lines = new java.util.ArrayList<>(List.of(line("03", Direction.CREDIT, "1.00", "1.00")));
            Statement statement = StatementCalculator.calculate(ACCOUNT, OCTOBER, BigDecimal.ZERO, lines);

            lines.clear();

            assertThat(statement.lines()).hasSize(1);
        }

        @Test
        void signedAmount_isPositiveForCredit_negativeForDebit() {
            assertThat(line("01", Direction.CREDIT, "5.00", "5.00").signedAmount()).isEqualByComparingTo("5.00");
            assertThat(line("01", Direction.DEBIT, "5.00", "0.00").signedAmount()).isEqualByComparingTo("-5.00");
        }
    }

    @Nested
    @DisplayName("StatementPeriod")
    class Periods {

        @Test
        void aMonthIsAHalfOpenRangeInUtc() {
            assertThat(OCTOBER.start()).isEqualTo(Instant.parse("2026-10-01T00:00:00Z"));
            assertThat(OCTOBER.endExclusive()).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
            assertThat(OCTOBER.text()).isEqualTo("2026-10");
        }

        @Test
        void decemberEndsInTheNextYear() {
            assertThat(StatementPeriod.parse("2026-12").endExclusive()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", "2026", "2026-1", "2026-13", "26-10", "2026-10-01", "October"})
        void anythingElseIsRejected(String text) {
            assertThatThrownBy(() -> StatementPeriod.parse(text))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("2026-11");
        }
    }

    @Nested
    @DisplayName("BalanceCheck")
    class Balances {

        @Test
        void storedBalanceEqualToTheLedger_isFine() {
            assertThat(BalanceCheck.check(new BalanceSnapshot(1, amount("750.00"), amount("750.0000"), BigDecimal.ZERO)))
                    .isEmpty();
        }

        @Test
        @DisplayName("stored 755, ledger 750 -> mismatch with difference +5")
        void storedBalanceDifferentFromTheLedger_isAMismatch() {
            Optional<Discrepancy> found =
                    BalanceCheck.check(new BalanceSnapshot(1, amount("755.00"), amount("750.00"), BigDecimal.ZERO));

            assertThat(found).isPresent();
            assertThat(found.get().type()).isEqualTo(Discrepancy.Type.BALANCE_MISMATCH);
            assertThat(found.get().accountId()).isEqualTo(1L);
            assertThat(found.get().storedBalance()).isEqualByComparingTo("755.00");
            assertThat(found.get().ledgerBalance()).isEqualByComparingTo("750.00");
            assertThat(found.get().difference()).isEqualByComparingTo("5.00");
            assertThat(found.get().journalId()).isNull();
        }

        @Test
        @DisplayName("movements after the cut-off are taken off the stored balance before comparing")
        void entriesAfterTheCutoff_doNotCauseAFalseAlarm() {
            // today the account holds 900: 750 at the cut-off, plus 150 booked afterwards
            assertThat(BalanceCheck.check(new BalanceSnapshot(1, amount("900.00"), amount("750.00"), amount("150.00"))))
                    .isEmpty();
        }

        @Test
        void aNegativeDifferenceIsReportedToo() {
            Discrepancy found = BalanceCheck.check(
                    new BalanceSnapshot(1, amount("740.00"), amount("750.00"), BigDecimal.ZERO)).orElseThrow();

            assertThat(found.difference()).isEqualByComparingTo("-10.00");
        }

        @Test
        void unbalancedJournal_hasAJournalAndNoAccount() {
            Discrepancy discrepancy = Discrepancy.unbalancedJournal(42, amount("7.00"));

            assertThat(discrepancy.type()).isEqualTo(Discrepancy.Type.UNBALANCED_JOURNAL);
            assertThat(discrepancy.journalId()).isEqualTo(42L);
            assertThat(discrepancy.accountId()).isNull();
        }
    }

    @Nested
    @DisplayName("IdRange.split")
    class Ranges {

        @ParameterizedTest(name = "{0}..{1} in {2} parts -> {3}")
        @CsvSource({
            "1, 100, 4, '1-25 26-50 51-75 76-100'",
            "1, 10, 4, '1-3 4-6 7-9 10-10'",
            "5, 6, 4, '5-5 6-6'",
            "7, 7, 4, '7-7'",
            "1, 100, 1, '1-100'"
        })
        void coversEveryIdExactlyOnce(long min, long max, int parts, String expected) {
            String ranges = IdRange.split(min, max, parts).stream()
                    .map(range -> range.min() + "-" + range.max())
                    .reduce((left, right) -> left + " " + right).orElse("");

            assertThat(ranges).isEqualTo(expected);
        }

        @Test
        void emptyWhenThereIsNothing_andRejectsZeroParts() {
            assertThat(IdRange.split(0, -1, 4)).isEmpty();
            assertThatThrownBy(() -> IdRange.split(1, 10, 0)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    @DisplayName("JobParameterRules")
    class Parameters {

        @Test
        void validParametersPass() {
            JobParameterRules.validate("dailyReconciliationJob", Map.of("businessDate", "2026-11-30"));
            JobParameterRules.validate("monthlyStatementJob", Map.of("period", "2026-11", "runTag", "again"));
            assertThat(JobParameterRules.parseBusinessDate("2026-11-30")).isEqualTo(LocalDate.of(2026, 11, 30));
        }

        @Test
        void missingOrMalformedParametersAreRejectedWithAHelpfulMessage() {
            assertThatThrownBy(() -> JobParameterRules.validate("dailyReconciliationJob", Map.of()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("businessDate is required");
            assertThatThrownBy(() -> JobParameterRules.validate("dailyReconciliationJob", Map.of("businessDate", "30.11.2026")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("2026-11-30");
            assertThatThrownBy(() -> JobParameterRules.validate("monthlyStatementJob", Map.of()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("period");
            assertThatThrownBy(() -> JobParameterRules.validate("noSuchJob", Map.of()))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown job");
        }
    }
}
