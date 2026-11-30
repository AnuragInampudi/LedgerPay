package com.ledgerpay.account.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.ledgerpay.account.domain.LedgerEntry.Direction;
import com.ledgerpay.common.money.CurrencyMismatchException;
import com.ledgerpay.common.money.Money;
import com.ledgerpay.common.util.Luhn;

/** Pure unit tests of the ledger's rules: no Spring, no database. */
class AccountDomainTest {

    private static final UUID OWNER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private static Account account(String currency) {
        return Account.open(OWNER, AccountType.CHECKING, currency, "Everyday", "123456781236");
    }

    private static Money usd(String amount) {
        return Money.of(amount, "USD");
    }

    @Nested
    @DisplayName("AccountStatus")
    class Status {

        @ParameterizedTest(name = "{0} can send or receive money: {1}")
        @CsvSource({"ACTIVE, true", "FROZEN, false", "CLOSED, false"})
        void onlyActiveAccountsCanTransact(AccountStatus status, boolean expected) {
            assertThat(status.canTransact()).isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0} -> {1} allowed: {2}")
        @CsvSource({
            "ACTIVE, FROZEN, true",
            "FROZEN, ACTIVE, true",
            "ACTIVE, CLOSED, true",
            "FROZEN, CLOSED, true",
            // CLOSED is final: a closed account is never reopened
            "CLOSED, ACTIVE, false",
            "CLOSED, FROZEN, false",
            // changing to the same status is not a change
            "ACTIVE, ACTIVE, false",
            "FROZEN, FROZEN, false",
            "CLOSED, CLOSED, false"
        })
        void transitions(AccountStatus from, AccountStatus to, boolean allowed) {
            assertThat(from.canChangeTo(to)).isEqualTo(allowed);
        }
    }

    @Nested
    @DisplayName("AccountType")
    class Type {

        @ParameterizedTest
        @EnumSource(value = AccountType.class, names = {"CHECKING", "SAVINGS"})
        void customerTypes_areNotSystemAccounts(AccountType type) {
            assertThat(type.isSystem()).isFalse();
        }

        @Test
        void systemFunding_isASystemAccount() {
            assertThat(AccountType.SYSTEM_FUNDING.isSystem()).isTrue();
        }
    }

    @Nested
    @DisplayName("Account")
    class AccountRules {

        @Test
        void open_createsAnActiveAccountWithZeroBalance() {
            Account account = account("USD");

            assertThat(account.getPublicId()).isNotNull();
            assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
            assertThat(account.balance()).isEqualTo(usd("0"));
            assertThat(account.getOwnerUserId()).isEqualTo(OWNER);
            assertThat(account.isOwnedBy(OWNER)).isTrue();
            assertThat(account.isOwnedBy(UUID.randomUUID())).isFalse();
        }

        @Test
        void credit_increasesTheBalance() {
            Account account = account("USD");

            account.credit(usd("100.00"));
            account.credit(usd("0.50"));

            assertThat(account.balance()).isEqualTo(usd("100.50"));
        }

        @Test
        void debit_decreasesTheBalance() {
            Account account = account("USD");
            account.credit(usd("100.00"));

            account.debit(usd("30.25"));

            assertThat(account.balance()).isEqualTo(usd("69.75"));
        }

        @Test
        void debit_exactlyTheBalance_leavesZero() {
            Account account = account("USD");
            account.credit(usd("10.00"));

            account.debit(usd("10.00"));

            assertThat(account.balance().isZero()).isTrue();
        }

        @Test
        @DisplayName("a customer account can never go below zero")
        void debit_moreThanTheBalance_isRefused() {
            Account account = account("USD");
            account.credit(usd("10.00"));

            assertThat(account.hasSufficientFunds(usd("10.01"))).isFalse();
            assertThatThrownBy(() -> account.debit(usd("10.01"))).isInstanceOf(IllegalStateException.class);
            assertThat(account.balance()).isEqualTo(usd("10.00"));
        }

        @Test
        @DisplayName("a system funding account may go negative")
        void systemAccount_mayGoNegative() {
            Account funding = Account.open(OWNER, AccountType.SYSTEM_FUNDING, "USD", "Funding", "900000000019");

            assertThat(funding.hasSufficientFunds(usd("1000.00"))).isTrue();
            funding.debit(usd("1000.00"));

            assertThat(funding.balance()).isEqualTo(usd("-1000.00"));
        }

        @Test
        void amountInAnotherCurrency_isRefused() {
            Account account = account("USD");

            assertThatThrownBy(() -> account.credit(Money.of("10.00", "EUR"))).isInstanceOf(CurrencyMismatchException.class);
            assertThatThrownBy(() -> account.debit(Money.of("10.00", "EUR"))).isInstanceOf(CurrencyMismatchException.class);
        }

        @Test
        void zeroOrNegativeAmounts_areRefused() {
            Account account = account("USD");

            assertThatThrownBy(() -> account.credit(usd("0"))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> account.credit(usd("-1"))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> account.debit(usd("-1"))).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void changeStatus_followsTheTransitionRules() {
            Account account = account("USD");

            account.changeStatus(AccountStatus.FROZEN);
            assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
            assertThat(account.canTransact()).isFalse();

            account.changeStatus(AccountStatus.CLOSED);
            assertThatThrownBy(() -> account.changeStatus(AccountStatus.ACTIVE)).isInstanceOf(IllegalStateException.class);
        }

        @Test
        void maskedNumber_showsTheLastFourDigits() {
            assertThat(account("USD").maskedNumber()).isEqualTo("********1236");
        }

        @Test
        void equality_isBasedOnThePublicId() {
            Account first = account("USD");
            Account second = account("USD");

            assertThat(first).isEqualTo(first).isNotEqualTo(second).isNotEqualTo(null);
            int hashBefore = first.hashCode();
            first.credit(usd("5.00"));
            assertThat(first.hashCode()).isEqualTo(hashBefore);
        }
    }

    @Nested
    @DisplayName("JournalEntry")
    class Journal {

        @Test
        @DisplayName("a transfer journal has one DEBIT and one CREDIT of the same amount, with balances after")
        void transfer_createsTwoBalancedEntries() {
            Account source = account("USD");
            source.credit(usd("100.00"));
            Account destination = account("USD");

            JournalEntry journal = JournalEntry.post("PAY-1", JournalEntry.Type.TRANSFER, "rent",
                    source, destination, usd("40.00"), "user-1", NOW);

            assertThat(journal.getReference()).isEqualTo("PAY-1");
            assertThat(journal.getPublicId()).isNotNull();
            assertThat(journal.amount()).isEqualTo(usd("40.00"));
            assertThat(journal.getEntries()).hasSize(2);

            LedgerEntry debit = journal.getEntries().get(0);
            LedgerEntry credit = journal.getEntries().get(1);
            assertThat(debit.getDirection()).isEqualTo(Direction.DEBIT);
            assertThat(debit.getAccount()).isSameAs(source);
            assertThat(debit.getBalanceAfter()).isEqualByComparingTo("60.00");
            assertThat(credit.getDirection()).isEqualTo(Direction.CREDIT);
            assertThat(credit.getAccount()).isSameAs(destination);
            assertThat(credit.getBalanceAfter()).isEqualByComparingTo("40.00");

            // the accounts themselves were updated by the posting
            assertThat(source.balance()).isEqualTo(usd("60.00"));
            assertThat(destination.balance()).isEqualTo(usd("40.00"));
        }

        @Test
        @DisplayName("the invariant: credits minus debits of a journal is zero")
        void journal_isBalanced() {
            Account source = account("USD");
            source.credit(usd("100.00"));

            JournalEntry journal = JournalEntry.post("PAY-2", JournalEntry.Type.TRANSFER, null,
                    source, account("USD"), usd("12.34"), "user-1", NOW);

            assertThat(journal.isBalanced()).isTrue();
            assertThat(journal.getEntries().stream().map(LedgerEntry::signedAmount)
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)).isEqualByComparingTo("0");
        }

        @Test
        void entries_cannotBeChangedFromOutside() {
            Account source = account("USD");
            source.credit(usd("100.00"));
            JournalEntry journal = JournalEntry.post("PAY-3", JournalEntry.Type.TRANSFER, null,
                    source, account("USD"), usd("1.00"), "user-1", NOW);

            List<LedgerEntry> entries = journal.getEntries();

            assertThatThrownBy(() -> entries.remove(0)).isInstanceOf(UnsupportedOperationException.class);
        }

        @Test
        void posting_withInsufficientFunds_changesNothing() {
            Account source = account("USD");
            source.credit(usd("5.00"));
            Account destination = account("USD");

            assertThatThrownBy(() -> JournalEntry.post("PAY-4", JournalEntry.Type.TRANSFER, null,
                    source, destination, usd("5.01"), "user-1", NOW)).isInstanceOf(IllegalStateException.class);

            assertThat(source.balance()).isEqualTo(usd("5.00"));
            assertThat(destination.balance().isZero()).isTrue();
        }
    }

    @Nested
    @DisplayName("AccountNumberGenerator")
    class Numbers {

        @Test
        void generatesTwelveDigitsWithAValidLuhnCheckDigit() {
            AccountNumberGenerator generator = new AccountNumberGenerator(new Random(42));

            for (int i = 0; i < 200; i++) {
                String number = generator.next();
                assertThat(number).hasSize(12).containsOnlyDigits();
                assertThat(Luhn.isValid(number)).as(number).isTrue();
                // 9... is reserved for system accounts
                assertThat(number.charAt(0)).isNotEqualTo('9').isNotEqualTo('0');
            }
        }

        @Test
        void sameSeed_givesTheSameNumbers_differentSeedsDiffer() {
            assertThat(new AccountNumberGenerator(new Random(1)).next())
                    .isEqualTo(new AccountNumberGenerator(new Random(1)).next())
                    .isNotEqualTo(new AccountNumberGenerator(new Random(2)).next());
        }

        @ParameterizedTest
        @CsvSource({"900000000019", "900000000027", "900000000035"})
        @DisplayName("the seeded system account numbers are Luhn-valid")
        void seededSystemNumbers_areValid(String number) {
            assertThat(Luhn.isValid(number)).isTrue();
        }
    }
}
