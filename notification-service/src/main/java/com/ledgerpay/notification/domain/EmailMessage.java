package com.ledgerpay.notification.domain;

/**
 * An e-mail ready to be sent.
 *
 * @param template which of the texts in EmailTemplates produced it; stored in the history
 */
public record EmailMessage(String to, String subject, String body, String template) {

    /** The address is personal data: keep it out of logs. */
    @Override
    public String toString() {
        return "EmailMessage[template=" + template + ", subject=" + subject + "]";
    }
}
