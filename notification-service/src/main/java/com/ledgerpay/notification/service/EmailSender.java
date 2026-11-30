package com.ledgerpay.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.notification.config.NotificationProperties;
import com.ledgerpay.notification.domain.EmailMessage;
import com.ledgerpay.notification.domain.TransientNotificationException;

/**
 * Sends an e-mail through Spring's {@link JavaMailSender}. Locally the SMTP server is Mailpit,
 * which accepts every mail and shows it in a web inbox instead of delivering it.
 *
 * <p>A failure to send (server down, connection refused) is translated into a
 * {@link TransientNotificationException}: the problem is expected to pass, so the event should
 * be delivered again later.
 */
@Service
public class EmailSender {

    private static final Logger log = LoggerFactory.getLogger(EmailSender.class);

    private final JavaMailSender mailSender;
    private final NotificationProperties properties;

    public EmailSender(JavaMailSender mailSender, NotificationProperties properties) {
        this.mailSender = mailSender;
        this.properties = properties;
    }

    public void send(EmailMessage email) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(email.to());
        message.setSubject(email.subject());
        message.setText(email.body());
        try {
            mailSender.send(message);
            log.info("Sent {} e-mail to {}", email.template(), Masking.email(email.to()));
        } catch (MailException e) {
            throw new TransientNotificationException("The mail server did not accept the message", e);
        }
    }
}
