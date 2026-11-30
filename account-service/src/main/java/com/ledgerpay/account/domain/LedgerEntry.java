package com.ledgerpay.account.domain;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;

/**
 * One movement on one account. Append-only: every column is {@code updatable = false}, there are
 * no setters, and no code deletes a row.
 *
 * <p>{@code balanceAfter} stores the account balance right after this entry. A statement can then
 * be printed by reading the entries alone, without recalculating from the beginning of time.
 */
@Entity
@Table(name = "LEDGER_ENTRIES")
public class LedgerEntry {

    public enum Direction {
        /** Money leaves the account. */
        DEBIT,
        /** Money arrives on the account. */
        CREDIT
    }

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "ledger_entries_seq")
    @SequenceGenerator(name = "ledger_entries_seq", sequenceName = "LEDGER_ENTRIES_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    /**
     * LAZY: loading an entry does not automatically load its journal. JPA's default for
     * {@code @ManyToOne} is EAGER, which silently adds a query per row - so every association
     * here is declared LAZY and fetched explicitly where it is needed.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "JOURNAL_ID", nullable = false, updatable = false)
    private JournalEntry journal;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ACCOUNT_ID", nullable = false, updatable = false)
    private Account account;

    @Enumerated(EnumType.STRING)
    @Column(name = "DIRECTION", nullable = false, updatable = false, length = 10)
    private Direction direction;

    /** Always positive; the direction says which way it went. */
    @Column(name = "AMOUNT", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "BALANCE_AFTER", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal balanceAfter;

    @Column(name = "CREATED_AT", nullable = false, updatable = false)
    private Instant createdAt;

    /** Required by JPA. */
    protected LedgerEntry() {
    }

    LedgerEntry(JournalEntry journal, Account account, Direction direction, BigDecimal amount,
                BigDecimal balanceAfter, Instant createdAt) {
        this.journal = journal;
        this.account = account;
        this.direction = direction;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.createdAt = createdAt;
    }

    /** Credit counts as plus, debit as minus. The entries of a journal sum to zero. */
    public BigDecimal signedAmount() {
        return direction == Direction.CREDIT ? amount : amount.negate();
    }

    public Long getId() {
        return id;
    }

    public JournalEntry getJournal() {
        return journal;
    }

    public Account getAccount() {
        return account;
    }

    public Direction getDirection() {
        return direction;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getBalanceAfter() {
        return balanceAfter;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
