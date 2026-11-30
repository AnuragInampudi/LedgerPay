package com.ledgerpay.payment.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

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
 * One attempt by a customer to pay someone. This service records the attempt and its outcome;
 * the money itself is moved by account-service.
 *
 * <p>Every status change goes through {@link PaymentStateMachine}, so the entity can never be
 * put into a state the diagram does not allow.
 */
@Entity
@Table(name = "PAYMENTS")
public class Payment extends AuditedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "payments_seq")
    @SequenceGenerator(name = "payments_seq", sequenceName = "PAYMENTS_SEQ", allocationSize = 50)
    @Column(name = "ID")
    private Long id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PUBLIC_ID", nullable = false, updatable = false, length = 36)
    private UUID publicId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "PAYER_USER_ID", nullable = false, updatable = false, length = 36)
    private UUID payerUserId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "SOURCE_ACCOUNT_ID", nullable = false, updatable = false, length = 36)
    private UUID sourceAccountId;

    /** Stored masked: this service has no reason to keep the payer's full account number. */
    @Column(name = "SOURCE_ACCOUNT_MASKED", nullable = false, updatable = false, length = 12)
    private String sourceAccountMasked;

    @Column(name = "DESTINATION_ACCOUNT_NUMBER", nullable = false, updatable = false, length = 12)
    private String destinationAccountNumber;

    @Column(name = "AMOUNT", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "CURRENCY", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "DESCRIPTION", updatable = false, length = 200)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 30)
    private PaymentStatus status;

    @Column(name = "FAILURE_CODE", length = 60)
    private String failureCode;

    @Column(name = "FAILURE_REASON", length = 300)
    private String failureReason;

    /**
     * The reference under which account-service books the transfer. It equals the public ID, is
     * fixed at creation and is sent on every attempt - which is what makes a retry safe: the
     * ledger books a reference only once.
     */
    @Column(name = "LEDGER_REFERENCE", nullable = false, updatable = false, length = 64)
    private String ledgerReference;

    /** How often the verification job has looked at this payment. */
    @Column(name = "ATTEMPTS", nullable = false)
    private int attempts;

    @Column(name = "NEXT_VERIFICATION_AT")
    private Instant nextVerificationAt;

    /** Required by JPA. */
    protected Payment() {
    }

    public static Payment initiate(UUID payerUserId, UUID sourceAccountId, String sourceAccountMasked,
                                   String destinationAccountNumber, Money amount, String description) {
        Payment payment = new Payment();
        payment.publicId = UUID.randomUUID();
        payment.payerUserId = payerUserId;
        payment.sourceAccountId = sourceAccountId;
        payment.sourceAccountMasked = sourceAccountMasked;
        payment.destinationAccountNumber = destinationAccountNumber;
        payment.amount = amount.amount();
        payment.currency = amount.currency().getCurrencyCode();
        payment.description = description;
        payment.status = PaymentStatus.INITIATED;
        payment.ledgerReference = payment.publicId.toString();
        return payment;
    }

    public void startProcessing() {
        moveTo(PaymentStatus.PROCESSING);
    }

    public void complete() {
        moveTo(PaymentStatus.COMPLETED);
        nextVerificationAt = null;
    }

    public void fail(String code, String reason) {
        moveTo(PaymentStatus.FAILED);
        failureCode = code;
        failureReason = reason == null || reason.length() <= 300 ? reason : reason.substring(0, 300);
        nextVerificationAt = null;
    }

    /** The outcome of the transfer call is unknown; the verification job will find out later. */
    public void markPendingVerification(Instant firstCheckAt) {
        moveTo(PaymentStatus.PENDING_VERIFICATION);
        nextVerificationAt = firstCheckAt;
    }

    /** The job looked and still does not know: count the attempt and schedule the next look. */
    public void recordVerificationAttempt(Instant nextCheckAt) {
        attempts++;
        nextVerificationAt = nextCheckAt;
    }

    private void moveTo(PaymentStatus target) {
        PaymentStateMachine.requireTransition(status, target);
        status = target;
    }

    public Money amount() {
        return new Money(amount, Currency.getInstance(currency));
    }

    public boolean isPaidBy(UUID userId) {
        return payerUserId.equals(userId);
    }

    public Long getId() {
        return id;
    }

    public UUID getPublicId() {
        return publicId;
    }

    public UUID getPayerUserId() {
        return payerUserId;
    }

    public UUID getSourceAccountId() {
        return sourceAccountId;
    }

    public String getSourceAccountMasked() {
        return sourceAccountMasked;
    }

    public String getDestinationAccountNumber() {
        return destinationAccountNumber;
    }

    public String getCurrency() {
        return currency;
    }

    public String getDescription() {
        return description;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getFailureCode() {
        return failureCode;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public String getLedgerReference() {
        return ledgerReference;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getNextVerificationAt() {
        return nextVerificationAt;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Payment that && publicId != null && publicId.equals(that.getPublicId());
    }

    @Override
    public int hashCode() {
        return publicId == null ? 0 : publicId.hashCode();
    }

    @Override
    public String toString() {
        return "Payment[" + publicId + ", " + status + "]";
    }
}
