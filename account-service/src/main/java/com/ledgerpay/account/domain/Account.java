package com.ledgerpay.account.domain;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.common.money.CurrencyMismatchException;
import com.ledgerpay.common.money.Money;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * An account and its current balance.
 *
 * <p>The balance is a cached total. The truth is the list of ledger entries; the balance must
 * always equal their sum, and the nightly reconciliation job checks that it does.
 *
 * <p>There is no {@code setBalance}. The balance changes only through {@link #debit} and
 * {@link #credit}, and those are only called by {@link JournalEntry#post}, which records a
 * ledger entry for each. So a balance can never change without leaving a trace.
 */
@Entity
@Table(name = "ACCOUNTS")
public class Account extends AuditedEntity {

    /** Owner of the system accounts: the "nil" UUID, i.e. nobody. */
    public static final UUID SYSTEM_OWNER = new UUID(0L, 0L);

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "accounts_seq")
    @SequenceGenerator(name = "accounts_seq", sequenceName = "ACCOUNTS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PUBLIC_ID", nullable = false, updatable = false, length = 36)
    private UUID publicId;

    @Column(name = "ACCOUNT_NUMBER", nullable = false, updatable = false, length = 12)
    private String accountNumber;

    /** The user's public ID from auth-service. Only an ID: no foreign key can cross service boundaries. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "OWNER_USER_ID", nullable = false, updatable = false, length = 36)
    private UUID ownerUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "TYPE", nullable = false, updatable = false, length = 20)
    private AccountType type;

    @Column(name = "CURRENCY", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "BALANCE", nullable = false, precision = 19, scale = 4)
    private BigDecimal balance;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 20)
    private AccountStatus status;

    @Column(name = "NICKNAME", length = 100)
    private String nickname;

    /** Required by JPA. */
    protected Account() {
    }

    public static Account open(UUID ownerUserId, AccountType type, String currencyCode, String nickname,
                               String accountNumber) {
        Account account = new Account();
        account.publicId = UUID.randomUUID();
        account.ownerUserId = ownerUserId;
        account.type = type;
        account.currency = Currency.getInstance(currencyCode).getCurrencyCode(); // rejects unknown codes
        account.nickname = nickname;
        account.accountNumber = accountNumber;
        account.balance = BigDecimal.ZERO;
        account.status = AccountStatus.ACTIVE;
        return account;
    }

    /** Would the balance stay at or above zero? System accounts always say yes. */
    public boolean hasSufficientFunds(Money amount) {
        requireSameCurrency(amount);
        return type.isSystem() || balance.compareTo(amount.amount()) >= 0;
    }

    /** Takes money out. Package-private callers only in practice: see {@link JournalEntry#post}. */
    void debit(Money amount) {
        requirePositive(amount);
        if (!hasSufficientFunds(amount)) {
            // The service checks this first and answers politely; reaching this line is a bug.
            throw new IllegalStateException("Insufficient funds on account " + maskedNumber());
        }
        balance = balance.subtract(amount.amount());
    }

    /** Puts money in. */
    void credit(Money amount) {
        requirePositive(amount);
        balance = balance.add(amount.amount());
    }

    public void changeStatus(AccountStatus target) {
        if (!status.canChangeTo(target)) {
            throw new IllegalStateException("Account status cannot change from " + status + " to " + target);
        }
        status = target;
    }

    private void requirePositive(Money amount) {
        requireSameCurrency(amount);
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("Amount must be greater than zero");
        }
    }

    private void requireSameCurrency(Money amount) {
        if (!currency.equals(amount.currency().getCurrencyCode())) {
            throw new CurrencyMismatchException(Currency.getInstance(currency), amount.currency());
        }
    }

    public Money balance() {
        return new Money(balance, Currency.getInstance(currency));
    }

    public boolean isOwnedBy(UUID userId) {
        return ownerUserId.equals(userId);
    }

    public boolean canTransact() {
        return status.canTransact();
    }

    /** {@code ********1234} - the only form of the number that may appear in logs and messages. */
    public String maskedNumber() {
        return Masking.accountNumber(accountNumber);
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public String getAccountNumber() {
        return accountNumber;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public AccountType getType() {
        return type;
    }

    public String getCurrency() {
        return currency;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public String getNickname() {
        return nickname;
    }

    /** Identity is the public ID: it exists before the row is inserted and never changes. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Account that && publicId != null && publicId.equals(that.getPublicId());
    }

    @Override
    public int hashCode() {
        return publicId == null ? 0 : publicId.hashCode();
    }

    @Override
    public String toString() {
        return "Account[" + maskedNumber() + ", " + currency + ", " + status + "]";
    }
}
