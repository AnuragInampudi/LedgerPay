package com.ledgerpay.account.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.ledgerpay.account.domain.LedgerEntry.Direction;
import com.ledgerpay.common.money.Money;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * One business event in the ledger - a transfer or a deposit - together with its ledger entries.
 *
 * <p><strong>Double-entry bookkeeping:</strong> money is never "changed" on one account. It is
 * moved: every journal has a DEBIT on one account and a CREDIT of the same amount on another.
 * So for each journal, credits minus debits is zero, and for the whole system the sum of all
 * balances is zero. If it is not, something was booked wrongly - and it can be detected.
 *
 * <p>A journal is immutable once created: there are no setters, and the entries list cannot be
 * modified from outside.
 */
@Entity
@Table(name = "JOURNAL_ENTRIES")
public class JournalEntry {

    public enum Type {
        TRANSFER,
        DEPOSIT,
        /** A new journal that undoes an earlier one. History is corrected by adding, never by editing. */
        REVERSAL
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "journal_entries_seq")
    @SequenceGenerator(name = "journal_entries_seq", sequenceName = "JOURNAL_ENTRIES_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PUBLIC_ID", nullable = false, updatable = false, length = 36)
    private UUID publicId;

    /** The caller's own ID for this event (payment ID, deposit key). UNIQUE in the database. */
    @Column(name = "REFERENCE", nullable = false, updatable = false, length = 64)
    private String reference;

    @Enumerated(EnumType.STRING)
    @Column(name = "TYPE", nullable = false, updatable = false, length = 20)
    private Type type;

    @Column(name = "DESCRIPTION", updatable = false, length = 200)
    private String description;

    @Column(name = "CURRENCY", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "AMOUNT", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "CREATED_BY", nullable = false, updatable = false, length = 64)
    private String createdBy;

    /**
     * The entries belong to the journal: saving the journal saves them (cascade PERSIST).
     * {@code mappedBy} says the foreign key column lives in LEDGER_ENTRIES.JOURNAL_ID.
     */
    @OneToMany(mappedBy = "journal", cascade = CascadeType.PERSIST)
    @OrderBy("id")
    private List<LedgerEntry> entries = new ArrayList<>();

    /** Required by JPA. */
    protected JournalEntry() {
    }

    /**
     * Books a movement of {@code amount} from {@code source} to {@code destination}: updates both
     * balances and creates the journal with its two entries. This is the ONLY code that changes a
     * balance.
     *
     * <p>The caller must hold a database lock on both accounts and must have checked the
     * business rules (active, same currency, enough money).
     */
    public static JournalEntry post(String reference, Type type, String description, Account source,
                                    Account destination, Money amount, String createdBy, Instant now) {
        JournalEntry journal = new JournalEntry();
        journal.publicId = UUID.randomUUID();
        journal.reference = reference;
        journal.type = type;
        journal.description = description;
        journal.currency = amount.currency().getCurrencyCode();
        journal.amount = amount.amount();
        journal.createdBy = createdBy;
        journal.createdAt = now;

        // debit first: if it is refused (insufficient funds), nothing has been changed yet
        source.debit(amount);
        destination.credit(amount);

        journal.entries.add(new LedgerEntry(journal, source, Direction.DEBIT, amount.amount(), source.balance().amount(), now));
        journal.entries.add(new LedgerEntry(journal, destination, Direction.CREDIT, amount.amount(), destination.balance().amount(), now));

        if (!journal.isBalanced()) {
            throw new IllegalStateException("Journal " + reference + " is not balanced");
        }
        return journal;
    }

    /** The double-entry invariant: all signed amounts (credit +, debit -) add up to zero. */
    public boolean isBalanced() {
        BigDecimal sum = entries.stream().map(LedgerEntry::signedAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.signum() == 0;
    }

    public Money amount() {
        return new Money(amount, Currency.getInstance(currency));
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public String getReference() {
        return reference;
    }

    public Type getType() {
        return type;
    }

    public String getDescription() {
        return description;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public List<LedgerEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    /** The entry on the account money was taken from. */
    public LedgerEntry debitEntry() {
        return entries.stream().filter(entry -> entry.getDirection() == Direction.DEBIT).findFirst().orElseThrow();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof JournalEntry that && publicId != null && publicId.equals(that.getPublicId());
    }

    @Override
    public int hashCode() {
        return publicId == null ? 0 : publicId.hashCode();
    }
}
