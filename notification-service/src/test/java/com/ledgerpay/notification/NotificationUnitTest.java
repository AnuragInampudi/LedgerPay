package com.ledgerpay.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.apache.activemq.command.ActiveMQBytesMessage;
import org.apache.activemq.command.ActiveMQTextMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.events.JmsHeaders;
import com.ledgerpay.events.PaymentCompleted;
import com.ledgerpay.events.PaymentFailed;
import com.ledgerpay.events.StatementGenerated;
import com.ledgerpay.events.UserRegistered;
import com.ledgerpay.notification.config.NotificationProperties;
import com.ledgerpay.notification.domain.EmailMessage;
import com.ledgerpay.notification.domain.EmailTemplates;
import com.ledgerpay.notification.domain.Notification;
import com.ledgerpay.notification.domain.PoisonMessageException;
import com.ledgerpay.notification.domain.ProcessedMessage;
import com.ledgerpay.notification.domain.TransientNotificationException;
import com.ledgerpay.notification.domain.UserContact;
import com.ledgerpay.notification.messaging.LedgerPayEventMessageConverter;
import com.ledgerpay.notification.repository.NotificationRepository;
import com.ledgerpay.notification.repository.ProcessedMessageRepository;
import com.ledgerpay.notification.repository.UserContactRepository;
import com.ledgerpay.notification.service.EmailSender;
import com.ledgerpay.notification.service.NotificationHandler;
import com.ledgerpay.notification.service.NotificationRecorder;
import com.ledgerpay.notification.service.NotificationRecorder.NotificationView;

import tools.jackson.databind.json.JsonMapper;

/** Unit tests of notification-service: no Spring context, no broker, no database, no mail server. */
class NotificationUnitTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final UUID USER = UUID.randomUUID();
    private static final NotificationProperties PROPERTIES =
            new NotificationProperties("no-reply@ledgerpay.dev", 3, Duration.ofSeconds(1), "2-5");

    private static UserContact contact() {
        return new UserContact(USER, "sai@example.com", "Sai Example", NOW);
    }

    private static PaymentCompleted paymentCompleted() {
        return new PaymentCompleted(UUID.randomUUID(), UUID.randomUUID(), USER, "********1236", "********1235",
                "250.00", "USD", NOW);
    }

    @Nested
    @DisplayName("EmailTemplates")
    class Templates {

        @Test
        void welcome_greetsByName() {
            EmailMessage mail = EmailTemplates.welcome(new UserRegistered(UUID.randomUUID(), USER, "sai@example.com", "Sai Example", NOW));

            assertThat(mail.to()).isEqualTo("sai@example.com");
            assertThat(mail.subject()).isEqualTo("Welcome to LedgerPay");
            assertThat(mail.body()).contains("Hello Sai Example");
            assertThat(mail.template()).isEqualTo("WELCOME");
        }

        @Test
        void paymentCompleted_showsAmountAndOnlyMaskedAccounts() {
            PaymentCompleted event = paymentCompleted();

            EmailMessage mail = EmailTemplates.paymentCompleted(event, contact());

            assertThat(mail.to()).isEqualTo("sai@example.com");
            assertThat(mail.subject()).isEqualTo("Payment of 250.00 USD completed");
            assertThat(mail.body()).contains("250.00 USD", "********1236", "********1235", event.paymentId().toString());
        }

        @ParameterizedTest(name = "{0} is explained as: {1}")
        @CsvSource({
            "INSUFFICIENT_FUNDS, There was not enough money in the account",
            "ACCOUNT_NOT_ACTIVE, One of the accounts is frozen or closed",
            "VERIFICATION_TIMEOUT, The payment could not be confirmed in time",
            "SOME_NEW_CODE, The payment was declined"
        })
        void paymentFailed_explainsTheReasonInPlainWords(String code, String expectedReason) {
            EmailMessage mail = EmailTemplates.paymentFailed(
                    new PaymentFailed(UUID.randomUUID(), UUID.randomUUID(), USER, "99.00", "USD", code, NOW), contact());

            assertThat(mail.subject()).isEqualTo("Payment of 99.00 USD failed");
            assertThat(mail.body()).contains(expectedReason).contains("No money was taken");
            // the internal code itself is not shown to the customer
            assertThat(mail.body()).doesNotContain(code);
        }

        @Test
        void statement_showsPeriodAndClosingBalance() {
            EmailMessage mail = EmailTemplates.statementGenerated(
                    new StatementGenerated(UUID.randomUUID(), USER, "********1236", "2026-11", "1750.00", "USD", NOW), contact());

            assertThat(mail.subject()).isEqualTo("Your LedgerPay statement for 2026-11");
            assertThat(mail.body()).contains("1750.00 USD", "********1236");
        }

        @Test
        void emailMessage_toStringHidesTheAddress() {
            assertThat(new EmailMessage("sai@example.com", "Hi", "body", "WELCOME").toString()).doesNotContain("sai@example.com");
        }
    }

    @Nested
    @DisplayName("LedgerPayEventMessageConverter")
    class Converter {

        private final JsonMapper mapper = JsonMapper.builder().build();
        private final LedgerPayEventMessageConverter converter = new LedgerPayEventMessageConverter(mapper);

        private ActiveMQTextMessage message(String body, String eventType) throws Exception {
            ActiveMQTextMessage message = new ActiveMQTextMessage();
            message.setText(body);
            if (eventType != null) {
                message.setStringProperty(JmsHeaders.EVENT_TYPE, eventType);
            }
            return message;
        }

        @Test
        void validMessage_becomesTheRightRecord() throws Exception {
            PaymentCompleted event = paymentCompleted();

            Object converted = converter.fromMessage(message(mapper.writeValueAsString(event), "PaymentCompleted"));

            assertThat(converted).isEqualTo(event);
        }

        @Test
        void unknownOrMissingType_isPoison() throws Exception {
            assertThatThrownBy(() -> converter.fromMessage(message("{}", "java.lang.Runtime")))
                    .isInstanceOf(PoisonMessageException.class).hasMessageContaining("Unknown event type");
            assertThatThrownBy(() -> converter.fromMessage(message("{}", null))).isInstanceOf(PoisonMessageException.class);
        }

        @Test
        void brokenJson_orJsonWithoutEventId_isPoison() throws Exception {
            assertThatThrownBy(() -> converter.fromMessage(message("{ not json", "PaymentCompleted")))
                    .isInstanceOf(PoisonMessageException.class);
            assertThatThrownBy(() -> converter.fromMessage(message("{}", "PaymentCompleted")))
                    .isInstanceOf(PoisonMessageException.class).hasMessageContaining("eventId");
        }

        @Test
        void nonTextMessage_isPoison_andSendingIsNotSupported() {
            assertThatThrownBy(() -> converter.fromMessage(new ActiveMQBytesMessage())).isInstanceOf(PoisonMessageException.class);
            assertThatThrownBy(() -> converter.toMessage("x", null)).isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Nested
    @DisplayName("NotificationHandler")
    class Handler {

        private final NotificationRecorder recorder = mock(NotificationRecorder.class);
        private final EmailSender emailSender = mock(EmailSender.class);
        private final NotificationHandler handler = new NotificationHandler(recorder, emailSender, PROPERTIES);

        @Test
        @DisplayName("send first, then record - in that order")
        void paymentEvent_sendsThenRecords() {
            PaymentCompleted event = paymentCompleted();
            when(recorder.contactOf(USER)).thenReturn(Optional.of(contact()));

            handler.handle(event, 1);

            ArgumentCaptor<EmailMessage> mail = ArgumentCaptor.forClass(EmailMessage.class);
            var order = inOrder(emailSender, recorder);
            order.verify(emailSender).send(mail.capture());
            order.verify(recorder).recordSent(eq(event.eventId()), eq(USER), any(EmailMessage.class));
            assertThat(mail.getValue().template()).isEqualTo("PAYMENT_COMPLETED");
            assertThat(mail.getValue().to()).isEqualTo("sai@example.com");
        }

        @Test
        void alreadyProcessedEvent_isSkippedCompletely() {
            PaymentCompleted event = paymentCompleted();
            when(recorder.alreadyProcessed(event.eventId())).thenReturn(true);

            handler.handle(event, 1);

            verifyNoInteractions(emailSender);
            verify(recorder, never()).recordSent(any(), any(), any());
        }

        @Test
        void userRegistered_storesTheContactBeforeSendingTheWelcomeMail() {
            UserRegistered event = new UserRegistered(UUID.randomUUID(), USER, "sai@example.com", "Sai Example", NOW);

            handler.handle(event, 1);

            var order = inOrder(recorder, emailSender);
            order.verify(recorder).saveContact(USER, "sai@example.com", "Sai Example");
            order.verify(emailSender).send(any(EmailMessage.class));
            order.verify(recorder).recordSent(eq(event.eventId()), eq(USER), any(EmailMessage.class));
        }

        @Test
        void failedAndStatementEvents_areMailedToTheirUser() {
            when(recorder.contactOf(USER)).thenReturn(Optional.of(contact()));
            PaymentFailed failed = new PaymentFailed(UUID.randomUUID(), UUID.randomUUID(), USER, "9.00", "USD", "INSUFFICIENT_FUNDS", NOW);
            StatementGenerated statement = new StatementGenerated(UUID.randomUUID(), USER, "********1236", "2026-11", "1.00", "USD", NOW);

            handler.handle(failed, 1);
            handler.handle(statement, 1);

            verify(recorder).recordSent(eq(failed.eventId()), eq(USER), any(EmailMessage.class));
            verify(recorder).recordSent(eq(statement.eventId()), eq(USER), any(EmailMessage.class));
        }

        @Test
        @DisplayName("no contact yet: transient, so the broker delivers the event again later")
        void unknownContact_isTransient() {
            when(recorder.contactOf(USER)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> handler.handle(paymentCompleted(), 1)).isInstanceOf(TransientNotificationException.class);

            verifyNoInteractions(emailSender);
        }

        @Test
        void mailServerDown_isRethrown_andNothingIsRecordedOnEarlyAttempts() {
            when(recorder.contactOf(USER)).thenReturn(Optional.of(contact()));
            doThrow(new TransientNotificationException("down")).when(emailSender).send(any());

            assertThatThrownBy(() -> handler.handle(paymentCompleted(), 3)).isInstanceOf(TransientNotificationException.class);

            verify(recorder, never()).recordFailed(any(), any(), any(), any());
            verify(recorder, never()).recordSent(any(), any(), any());
        }

        @Test
        @DisplayName("on the LAST delivery (1 + 3 redeliveries) a FAILED history row is written before giving up")
        void mailServerDown_onTheLastAttempt_recordsFailed() {
            PaymentCompleted event = paymentCompleted();
            when(recorder.contactOf(USER)).thenReturn(Optional.of(contact()));
            doThrow(new TransientNotificationException("down")).when(emailSender).send(any());

            assertThatThrownBy(() -> handler.handle(event, 4)).isInstanceOf(TransientNotificationException.class);

            verify(recorder).recordFailed(eq(event.eventId()), eq(USER), any(EmailMessage.class), eq("down"));
        }

        @Test
        @DisplayName("losing the race against a concurrent delivery of the same event is not an error")
        void duplicateKeyWhenRecording_isTreatedAsDone() {
            PaymentCompleted event = paymentCompleted();
            when(recorder.contactOf(USER)).thenReturn(Optional.of(contact()));
            doThrow(new DataIntegrityViolationException("PK_PROCESSED_MESSAGES")).when(recorder)
                    .recordSent(any(), any(), any());

            handler.handle(event, 1); // does not throw
        }
    }

    @Nested
    @DisplayName("NotificationRecorder and EmailSender")
    class RecorderAndSender {

        private final NotificationRepository notifications = mock(NotificationRepository.class);
        private final ProcessedMessageRepository processed = mock(ProcessedMessageRepository.class);
        private final UserContactRepository contacts = mock(UserContactRepository.class);
        private NotificationRecorder recorder;
        private final EmailMessage mail = new EmailMessage("sai@example.com", "Subject", "Body", "WELCOME");

        @BeforeEach
        void setUp() {
            recorder = new NotificationRecorder(notifications, processed, contacts, Clock.fixed(NOW, ZoneOffset.UTC));
        }

        @Test
        void recordSent_insertsTheProcessedRowFirst_thenTheHistoryRow() {
            UUID eventId = UUID.randomUUID();

            recorder.recordSent(eventId, USER, mail);

            ArgumentCaptor<ProcessedMessage> marker = ArgumentCaptor.forClass(ProcessedMessage.class);
            ArgumentCaptor<Notification> row = ArgumentCaptor.forClass(Notification.class);
            var order = inOrder(processed, notifications);
            order.verify(processed).saveAndFlush(marker.capture());
            order.verify(notifications).save(row.capture());
            assertThat(marker.getValue().getId()).isEqualTo(eventId.toString());
            assertThat(marker.getValue().isNew()).isTrue();
            assertThat(marker.getValue().getProcessedAt()).isEqualTo(NOW);
            assertThat(row.getValue().getStatus()).isEqualTo(Notification.Status.SENT);
            assertThat(row.getValue().getRecipientMasked()).isEqualTo("s**@example.com");
            assertThat(row.getValue().getCreatedAt()).isEqualTo(NOW);
        }

        @Test
        void recordFailed_writesAFailedRow_butDoesNotMarkTheEventAsProcessed() {
            recorder.recordFailed(UUID.randomUUID(), USER, mail, "mail server down");

            ArgumentCaptor<Notification> row = ArgumentCaptor.forClass(Notification.class);
            verify(notifications).save(row.capture());
            assertThat(row.getValue().getStatus()).isEqualTo(Notification.Status.FAILED);
            assertThat(row.getValue().getError()).isEqualTo("mail server down");
            verifyNoInteractions(processed);
        }

        @Test
        void contacts_processedCheck_andHistoryQueries() {
            UUID eventId = UUID.randomUUID();
            when(processed.existsById(eventId.toString())).thenReturn(true);
            when(contacts.findById(USER.toString())).thenReturn(Optional.of(contact()));
            Notification sent = Notification.sent(eventId, USER, mail, NOW);
            when(notifications.findByUserId(eq(USER), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(sent), Pageable.ofSize(20), 1));
            when(notifications.findByStatus(eq(Notification.Status.FAILED), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

            recorder.saveContact(USER, "sai@example.com", "Sai Example");

            verify(contacts).save(any(UserContact.class));
            assertThat(recorder.alreadyProcessed(eventId)).isTrue();
            assertThat(recorder.contactOf(USER)).map(UserContact::getEmail).contains("sai@example.com");
            PageResponse<NotificationView> history = recorder.historyOf(USER, 0, 20);
            assertThat(history.content()).hasSize(1);
            assertThat(history.content().get(0).recipient()).isEqualTo("s**@example.com");
            assertThat(history.content().get(0).status()).isEqualTo("SENT");
            assertThat(recorder.failed(0, 20).content()).isEmpty();
        }

        @Test
        void emailSender_buildsTheMail_andTranslatesAFailureIntoTransient() {
            JavaMailSender mailSender = mock(JavaMailSender.class);
            EmailSender sender = new EmailSender(mailSender, PROPERTIES);

            sender.send(mail);

            ArgumentCaptor<SimpleMailMessage> sentMail = ArgumentCaptor.forClass(SimpleMailMessage.class);
            verify(mailSender).send(sentMail.capture());
            assertThat(sentMail.getValue().getFrom()).isEqualTo("no-reply@ledgerpay.dev");
            assertThat(sentMail.getValue().getTo()).containsExactly("sai@example.com");
            assertThat(sentMail.getValue().getSubject()).isEqualTo("Subject");

            doThrow(new MailSendException("connection refused")).when(mailSender).send(any(SimpleMailMessage.class));
            assertThatThrownBy(() -> sender.send(mail)).isInstanceOf(TransientNotificationException.class);
        }
    }
}
