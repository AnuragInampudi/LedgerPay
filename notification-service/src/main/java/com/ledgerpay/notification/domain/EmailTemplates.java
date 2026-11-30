package com.ledgerpay.notification.domain;

import com.ledgerpay.events.PaymentCompleted;
import com.ledgerpay.events.PaymentFailed;
import com.ledgerpay.events.StatementGenerated;
import com.ledgerpay.events.UserRegistered;

/**
 * The texts of the e-mails. Plain Java: a text block ({@code """ ... """}) is a multi-line string
 * literal, and {@code formatted(...)} fills the {@code %s} placeholders in order. No template
 * engine is needed for four short plain-text mails.
 *
 * <p>Only what the events carry is used - account numbers arrive already masked.
 */
public final class EmailTemplates {

    public static final String WELCOME = "WELCOME";
    public static final String PAYMENT_COMPLETED = "PAYMENT_COMPLETED";
    public static final String PAYMENT_FAILED = "PAYMENT_FAILED";
    public static final String STATEMENT_GENERATED = "STATEMENT_GENERATED";

    private EmailTemplates() {
        // static methods only
    }

    public static EmailMessage welcome(UserRegistered event) {
        String body = """
                Hello %s,

                welcome to LedgerPay. Your account has been created.

                You can now open accounts and send payments.

                LedgerPay
                """.formatted(event.fullName());
        return new EmailMessage(event.email(), "Welcome to LedgerPay", body, WELCOME);
    }

    public static EmailMessage paymentCompleted(PaymentCompleted event, UserContact payer) {
        String body = """
                Hello %s,

                your payment of %s %s was completed.

                From account: %s
                To account:   %s
                Payment ID:   %s

                LedgerPay
                """.formatted(payer.getFullName(), event.amount(), event.currency(), event.sourceAccountMasked(),
                event.destinationAccountMasked(), event.paymentId());
        return new EmailMessage(payer.getEmail(), "Payment of %s %s completed".formatted(event.amount(), event.currency()),
                body, PAYMENT_COMPLETED);
    }

    public static EmailMessage paymentFailed(PaymentFailed event, UserContact payer) {
        String body = """
                Hello %s,

                your payment of %s %s could not be completed.

                Reason:     %s
                Payment ID: %s

                No money was taken from your account.

                LedgerPay
                """.formatted(payer.getFullName(), event.amount(), event.currency(), reasonFor(event.failureCode()),
                event.paymentId());
        return new EmailMessage(payer.getEmail(), "Payment of %s %s failed".formatted(event.amount(), event.currency()),
                body, PAYMENT_FAILED);
    }

    public static EmailMessage statementGenerated(StatementGenerated event, UserContact owner) {
        String body = """
                Hello %s,

                your statement for %s is ready.

                Account:         %s
                Closing balance: %s %s

                LedgerPay
                """.formatted(owner.getFullName(), event.period(), event.accountMasked(), event.closingBalance(),
                event.currency());
        return new EmailMessage(owner.getEmail(), "Your LedgerPay statement for " + event.period(), body,
                STATEMENT_GENERATED);
    }

    /** A sentence for the customer instead of an internal error code. Unknown codes get a neutral text. */
    static String reasonFor(String failureCode) {
        return switch (failureCode == null ? "" : failureCode) {
            case "INSUFFICIENT_FUNDS" -> "There was not enough money in the account";
            case "ACCOUNT_NOT_ACTIVE" -> "One of the accounts is frozen or closed";
            case "DESTINATION_ACCOUNT_NOT_FOUND" -> "The destination account does not exist";
            case "CURRENCY_MISMATCH" -> "The accounts use different currencies";
            case "VERIFICATION_TIMEOUT" -> "The payment could not be confirmed in time";
            default -> "The payment was declined";
        };
    }
}
