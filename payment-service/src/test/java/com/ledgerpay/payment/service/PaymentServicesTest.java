package com.ledgerpay.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.error.NotFoundException;
import com.ledgerpay.common.money.Money;
import com.ledgerpay.common.money.MoneyJacksonModule;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.LedgerPayEvent;
import com.ledgerpay.events.PaymentCompleted;
import com.ledgerpay.events.PaymentFailed;
import com.ledgerpay.payment.client.AccountClient.AccountInfo;
import com.ledgerpay.payment.client.AccountGateway;
import com.ledgerpay.payment.client.AccountGateway.TransferOutcome;
import com.ledgerpay.payment.client.AccountServiceRejection;
import com.ledgerpay.payment.client.AccountServiceUnavailableException;
import com.ledgerpay.payment.config.LimitSettings;
import com.ledgerpay.payment.config.PaymentProperties.IdempotencyProperties;
import com.ledgerpay.payment.config.PaymentProperties.VerificationProperties;
import com.ledgerpay.payment.domain.DailyAmountLimitRule;
import com.ledgerpay.payment.domain.IdempotencyRecord;
import com.ledgerpay.payment.domain.LimitProperties;
import com.ledgerpay.payment.domain.LimitRules;
import com.ledgerpay.payment.domain.Payment;
import com.ledgerpay.payment.domain.PaymentStatus;
import com.ledgerpay.payment.domain.RequestHasher;
import com.ledgerpay.payment.domain.SelfTransferRule;
import com.ledgerpay.payment.domain.SingleTransferMaxRule;
import com.ledgerpay.payment.messaging.OutboxService;
import com.ledgerpay.payment.repository.IdempotencyRecordRepository;
import com.ledgerpay.payment.repository.PaymentRepository;
import com.ledgerpay.payment.service.IdempotencyService.Begin;
import com.ledgerpay.payment.service.PaymentService.LimitsView;
import com.ledgerpay.payment.service.PaymentService.PaymentCommand;
import com.ledgerpay.payment.service.PaymentService.PaymentResult;
import com.ledgerpay.payment.service.PaymentTransactions.NewPayment;
import com.ledgerpay.payment.support.MutableClock;

import tools.jackson.databind.json.JsonMapper;

/**
 * Mockito unit tests of payment-service's service layer. Repositories, the outbox and the remote
 * gateway are mocks; the limit rules, the state machine and JSON are real.
 */
@ExtendWith(MockitoExtension.class)
class PaymentServicesTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final UUID USER = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String SOURCE_NUMBER = "123456781236";
    private static final String DESTINATION_NUMBER = "223456781235";

    private final MutableClock clock = new MutableClock(NOW);
    private final JsonMapper jsonMapper = JsonMapper.builder().addModule(new MoneyJacksonModule()).build();
    private final VerificationProperties verification =
            new VerificationProperties(Duration.ofSeconds(30), 5, Duration.ofMinutes(2));

    @Mock
    private PaymentRepository payments;
    @Mock
    private OutboxService outboxService;
    @Mock
    private IdempotencyRecordRepository idempotencyRecords;
    @Mock
    private LimitSettings limitSettings;

    private static Money usd(String amount) {
        return Money.of(amount, "USD");
    }

    private static Payment processingPayment() {
        Payment payment = Payment.initiate(USER, ACCOUNT, "********1236", DESTINATION_NUMBER, usd("250.00"), "rent");
        payment.startProcessing();
        return payment;
    }

    private void limitsAre(String daily, String single) {
        lenient().when(limitSettings.current()).thenReturn(new LimitProperties(new BigDecimal(daily), new BigDecimal(single)));
    }

    private PaymentTransactions transactions(IdempotencyStore store) {
        LimitRules rules = new LimitRules(List.of(new SelfTransferRule(), new SingleTransferMaxRule(), new DailyAmountLimitRule()));
        return new PaymentTransactions(payments, rules, limitSettings, outboxService, store, verification, jsonMapper, clock);
    }

    @Nested
    @DisplayName("IdempotencyService")
    class Idempotency {

        @Mock
        private IdempotencyStore store;

        private IdempotencyService service;
        private final UUID key = UUID.randomUUID();

        @BeforeEach
        void setUp() {
            service = new IdempotencyService(store);
        }

        private IdempotencyRecord existing(String hash) {
            return IdempotencyRecord.start(USER, key, hash, NOW, Duration.ofHours(24));
        }

        @Test
        void newKey_isStarted() {
            when(store.insert(USER, key, "hash")).thenReturn(42L);

            assertThat(service.begin(USER, key, "hash")).isEqualTo(new Begin.Started(42L));
        }

        @Test
        void knownKey_sameRequest_finished_isReplayedWithTheStoredResponse() {
            IdempotencyRecord record = existing("hash");
            record.complete(201, "{\"status\":\"COMPLETED\"}", UUID.randomUUID());
            when(store.insert(USER, key, "hash")).thenThrow(new DataIntegrityViolationException("UK_IDEMPOTENCY_USER_KEY"));
            when(store.find(USER, key)).thenReturn(Optional.of(record));

            assertThat(service.begin(USER, key, "hash")).isEqualTo(new Begin.Replay(201, "{\"status\":\"COMPLETED\"}"));
        }

        @Test
        void knownKey_sameRequest_stillRunning_is409() {
            when(store.insert(USER, key, "hash")).thenThrow(new DataIntegrityViolationException("dup"));
            when(store.find(USER, key)).thenReturn(Optional.of(existing("hash")));

            assertThatThrownBy(() -> service.begin(USER, key, "hash"))
                    .isInstanceOfSatisfying(ConflictException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("REQUEST_IN_PROGRESS"));
        }

        @Test
        void knownKey_differentRequest_is422() {
            when(store.insert(USER, key, "other-hash")).thenThrow(new DataIntegrityViolationException("dup"));
            when(store.find(USER, key)).thenReturn(Optional.of(existing("hash")));

            assertThatThrownBy(() -> service.begin(USER, key, "other-hash"))
                    .isInstanceOfSatisfying(BusinessRuleException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        }

        @Test
        void violationWithoutAnExistingRow_isNotSwallowed() {
            when(store.insert(USER, key, "hash")).thenThrow(new DataIntegrityViolationException("something else"));
            when(store.find(USER, key)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.begin(USER, key, "hash")).isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void release_deletesTheRow() {
            service.release(42L);

            verify(store).release(42L);
        }
    }

    @Nested
    @DisplayName("IdempotencyStore")
    class Store {

        private IdempotencyStore store;

        @BeforeEach
        void setUp() {
            store = new IdempotencyStore(idempotencyRecords, new IdempotencyProperties(Duration.ofHours(24)), clock);
        }

        @Test
        void insert_savesAnInProgressRecordThatExpiresIn24Hours() {
            when(idempotencyRecords.saveAndFlush(any(IdempotencyRecord.class))).thenAnswer(call -> call.getArgument(0));
            UUID key = UUID.randomUUID();

            store.insert(USER, key, "hash");

            ArgumentCaptor<IdempotencyRecord> saved = ArgumentCaptor.forClass(IdempotencyRecord.class);
            verify(idempotencyRecords).saveAndFlush(saved.capture());
            assertThat(saved.getValue().isCompleted()).isFalse();
            assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
            assertThat(saved.getValue().getIdempotencyKey()).isEqualTo(key);
            assertThat(saved.getValue().getUserId()).isEqualTo(USER);
        }

        @Test
        void complete_find_release_deleteExpired_delegateToTheRepository() {
            IdempotencyRecord record = IdempotencyRecord.start(USER, UUID.randomUUID(), "hash", NOW, Duration.ofHours(24));
            when(idempotencyRecords.findById(7L)).thenReturn(Optional.of(record));
            when(idempotencyRecords.findByUserIdAndIdempotencyKey(USER, record.getIdempotencyKey())).thenReturn(Optional.of(record));
            when(idempotencyRecords.deleteExpired(NOW)).thenReturn(3);
            UUID paymentId = UUID.randomUUID();

            store.complete(7L, 201, "{}", paymentId);

            assertThat(record.isCompleted()).isTrue();
            assertThat(record.getPaymentId()).isEqualTo(paymentId);
            assertThat(store.find(USER, record.getIdempotencyKey())).contains(record);
            store.release(7L);
            verify(idempotencyRecords).deleteById(7L);
            assertThat(store.deleteExpired(NOW)).isEqualTo(3);
        }
    }

    @Nested
    @DisplayName("PaymentTransactions")
    class Transactions {

        @Mock
        private IdempotencyStore store;

        private PaymentTransactions transactions;

        @BeforeEach
        void setUp() {
            transactions = transactions(store);
            limitsAre("5000.00", "2000.00");
        }

        private NewPayment request(String amount, String destination) {
            return new NewPayment(USER, ACCOUNT, SOURCE_NUMBER, destination, usd(amount), "rent");
        }

        private void usedTodayIs(String amount) {
            when(payments.sumAmountSince(eq(USER), eq("USD"), any(), any())).thenReturn(new BigDecimal(amount));
        }

        @Test
        void create_storesThePaymentAsProcessing_withAMaskedSourceNumber() {
            usedTodayIs("0");
            when(payments.save(any(Payment.class))).thenAnswer(call -> call.getArgument(0));

            Payment created = transactions.create(request("250.00", DESTINATION_NUMBER));

            assertThat(created.getStatus()).isEqualTo(PaymentStatus.PROCESSING);
            assertThat(created.getSourceAccountMasked()).isEqualTo("********1236");
            assertThat(created.getPayerUserId()).isEqualTo(USER);
        }

        @Test
        @DisplayName("usedToday is asked for the UTC day and only for statuses that count")
        void create_asksForTodaysTotalSinceMidnightUtc() {
            clock.set(Instant.parse("2026-12-01T23:59:59Z"));
            usedTodayIs("0");
            when(payments.save(any(Payment.class))).thenAnswer(call -> call.getArgument(0));

            transactions.create(request("1.00", DESTINATION_NUMBER));

            verify(payments).sumAmountSince(USER, "USD", PaymentTransactions.LIMIT_STATUSES,
                    Instant.parse("2026-12-01T00:00:00Z"));
            assertThat(PaymentTransactions.LIMIT_STATUSES).containsExactlyInAnyOrder(
                    PaymentStatus.COMPLETED, PaymentStatus.PROCESSING, PaymentStatus.PENDING_VERIFICATION);
        }

        @Test
        void create_refusesWhenALimitRuleObjects_andStoresNothing() {
            usedTodayIs("4500.00");

            assertThatThrownBy(() -> transactions.create(request("500.01", DESTINATION_NUMBER)))
                    .isInstanceOfSatisfying(BusinessRuleException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("DAILY_LIMIT_EXCEEDED"));
            assertThatThrownBy(() -> transactions.create(request("2000.01", DESTINATION_NUMBER)))
                    .hasMessageContaining("2000.00");
            assertThatThrownBy(() -> transactions.create(request("1.00", SOURCE_NUMBER)))
                    .isInstanceOfSatisfying(BusinessRuleException.class,
                            ex -> assertThat(ex.getErrorCode()).isEqualTo("SELF_TRANSFER_NOT_ALLOWED"));

            verify(payments, never()).save(any());
        }

        @Test
        void finish_posted_completesThePayment_enqueuesTheEvent_storesTheResponse() {
            Payment payment = processingPayment();
            when(payments.findById(1L)).thenReturn(Optional.of(payment));

            PaymentView view = transactions.finish(1L, new TransferOutcome.Posted(UUID.randomUUID()), 9L);

            assertThat(view.status()).isEqualTo("COMPLETED");
            assertThat(view.destinationAccountMasked()).isEqualTo("********1235");

            ArgumentCaptor<LedgerPayEvent> event = ArgumentCaptor.forClass(LedgerPayEvent.class);
            verify(outboxService).enqueue(event.capture(), eq(Destinations.PAYMENT_EVENTS), eq("Payment"),
                    eq(payment.getPublicId().toString()));
            assertThat(event.getValue()).isInstanceOfSatisfying(PaymentCompleted.class, completed -> {
                assertThat(completed.paymentId()).isEqualTo(payment.getPublicId());
                assertThat(completed.amount()).isEqualTo("250.00");
                assertThat(completed.currency()).isEqualTo("USD");
                assertThat(completed.sourceAccountMasked()).isEqualTo("********1236");
                assertThat(completed.occurredAt()).isEqualTo(NOW);
            });

            // the stored body is exactly what a replay will send
            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(store).complete(eq(9L), eq(201), body.capture(), eq(payment.getPublicId()));
            assertThat(jsonMapper.readValue(body.getValue(), PaymentView.class)).isEqualTo(view);
        }

        @Test
        void finish_rejected_failsThePaymentAndEnqueuesPaymentFailed() {
            Payment payment = processingPayment();
            when(payments.findById(1L)).thenReturn(Optional.of(payment));

            PaymentView view = transactions.finish(1L, new TransferOutcome.Rejected("INSUFFICIENT_FUNDS", "not enough"), 9L);

            assertThat(view.status()).isEqualTo("FAILED");
            assertThat(view.failureCode()).isEqualTo("INSUFFICIENT_FUNDS");
            ArgumentCaptor<LedgerPayEvent> event = ArgumentCaptor.forClass(LedgerPayEvent.class);
            verify(outboxService).enqueue(event.capture(), anyString(), anyString(), anyString());
            assertThat(event.getValue()).isInstanceOfSatisfying(PaymentFailed.class,
                    failed -> assertThat(failed.failureCode()).isEqualTo("INSUFFICIENT_FUNDS"));
        }

        @Test
        @DisplayName("unknown outcome: PENDING_VERIFICATION in 30 s, and NO event - nothing is known yet")
        void finish_unknown_parksThePayment() {
            Payment payment = processingPayment();
            when(payments.findById(1L)).thenReturn(Optional.of(payment));

            PaymentView view = transactions.finish(1L, new TransferOutcome.Unknown("timeout"), 9L);

            assertThat(view.status()).isEqualTo("PENDING_VERIFICATION");
            assertThat(payment.getNextVerificationAt()).isEqualTo(NOW.plusSeconds(30));
            verifyNoInteractions(outboxService);
            verify(store).complete(eq(9L), eq(201), anyString(), any());
        }

        @Test
        void resolve_movesAPendingPaymentToItsFinalStatus_andLeavesATerminalOneAlone() {
            Payment pending = processingPayment();
            pending.markPendingVerification(NOW);
            when(payments.findById(1L)).thenReturn(Optional.of(pending));

            assertThat(transactions.resolve(1L, new TransferOutcome.Posted(null))).isEqualTo(PaymentStatus.COMPLETED);
            // a second run of the job finds it already resolved: no exception, no second event
            assertThat(transactions.resolve(1L, new TransferOutcome.Rejected("X", "y"))).isEqualTo(PaymentStatus.COMPLETED);
            verify(outboxService, times(1)).enqueue(any(), anyString(), anyString(), anyString());
        }

        @Test
        void resolve_stillUnknown_countsAnAttemptAndReschedules() {
            Payment pending = processingPayment();
            pending.markPendingVerification(NOW);
            when(payments.findById(1L)).thenReturn(Optional.of(pending));
            clock.advance(Duration.ofMinutes(3));

            assertThat(transactions.resolve(1L, new TransferOutcome.Unknown("still down")))
                    .isEqualTo(PaymentStatus.PENDING_VERIFICATION);

            assertThat(pending.getAttempts()).isEqualTo(1);
            assertThat(pending.getNextVerificationAt()).isEqualTo(clock.instant().plusSeconds(30));
        }

        @Test
        void reschedule_onlyTouchesPendingPayments() {
            Payment pending = processingPayment();
            pending.markPendingVerification(NOW);
            Payment done = processingPayment();
            done.complete();
            when(payments.findById(1L)).thenReturn(Optional.of(pending));
            when(payments.findById(2L)).thenReturn(Optional.of(done));

            transactions.reschedule(1L);
            transactions.reschedule(2L);

            assertThat(pending.getAttempts()).isEqualTo(1);
            assertThat(done.getAttempts()).isZero();
        }

        @Test
        void usedToday_returnsMoneyInTheRequestedCurrency() {
            when(payments.sumAmountSince(eq(USER), eq("EUR"), any(), any())).thenReturn(new BigDecimal("12.5"));

            assertThat(transactions.usedToday(USER, "EUR")).isEqualTo(Money.of("12.50", "EUR"));
        }
    }

    @Nested
    @DisplayName("PaymentService (the orchestration)")
    class Orchestration {

        @Mock
        private IdempotencyService idempotency;
        @Mock
        private PaymentTransactions transactions;
        @Mock
        private AccountGateway accountGateway;

        private PaymentService service;
        private final UUID key = UUID.randomUUID();
        private final PaymentCommand command = new PaymentCommand(ACCOUNT, DESTINATION_NUMBER, "250.00", "USD", "rent");
        private final AccountInfo ownAccount = new AccountInfo(ACCOUNT, USER, "USD", "ACTIVE", SOURCE_NUMBER);

        @BeforeEach
        void setUp() {
            service = new PaymentService(idempotency, transactions, accountGateway, payments, limitSettings, jsonMapper, clock);
        }

        private void keyIsNew() {
            when(idempotency.begin(eq(USER), eq(key), anyString())).thenReturn(new Begin.Started(9L));
        }

        @Test
        void newPayment_runsTheFiveStepsInOrder() {
            keyIsNew();
            Payment payment = processingPayment();
            TransferOutcome outcome = new TransferOutcome.Posted(UUID.randomUUID());
            PaymentView view = PaymentView.of(payment);
            when(accountGateway.accountInfo(ACCOUNT)).thenReturn(Optional.of(ownAccount));
            when(transactions.create(any(NewPayment.class))).thenReturn(payment);
            when(accountGateway.transfer(payment)).thenReturn(outcome);
            when(transactions.finish(payment.getId(), outcome, 9L)).thenReturn(view);

            PaymentResult result = service.pay(USER, key, command);

            assertThat(result.replayed()).isFalse();
            assertThat(result.payment()).isSameAs(view);
            var order = org.mockito.Mockito.inOrder(idempotency, accountGateway, transactions);
            order.verify(idempotency).begin(USER, key,
                    RequestHasher.hash(ACCOUNT, DESTINATION_NUMBER, "250.00", "USD", "rent"));
            order.verify(accountGateway).accountInfo(ACCOUNT);
            order.verify(transactions).create(new NewPayment(USER, ACCOUNT, SOURCE_NUMBER, DESTINATION_NUMBER, usd("250.00"), "rent"));
            order.verify(accountGateway).transfer(payment);
            order.verify(transactions).finish(payment.getId(), outcome, 9L);
            verify(idempotency, never()).release(anyLong());
        }

        @Test
        void replay_returnsTheStoredResponse_andDoesNothingElse() {
            PaymentView stored = PaymentView.of(processingPayment());
            when(idempotency.begin(eq(USER), eq(key), anyString()))
                    .thenReturn(new Begin.Replay(201, jsonMapper.writeValueAsString(stored)));

            PaymentResult result = service.pay(USER, key, command);

            assertThat(result.replayed()).isTrue();
            assertThat(result.payment()).isEqualTo(stored);
            verifyNoInteractions(accountGateway, transactions);
        }

        @Test
        @DisplayName("someone else's account, a missing account and a 4xx from account-service all give 404 and free the key")
        void sourceAccountProblems_are404() {
            keyIsNew();
            when(accountGateway.accountInfo(ACCOUNT))
                    .thenReturn(Optional.of(new AccountInfo(ACCOUNT, UUID.randomUUID(), "USD", "ACTIVE", SOURCE_NUMBER)))
                    .thenReturn(Optional.empty())
                    .thenThrow(new AccountServiceRejection(403, "ACCESS_DENIED", "no"));

            for (int i = 0; i < 3; i++) {
                assertThatThrownBy(() -> service.pay(USER, key, command))
                        .isInstanceOfSatisfying(NotFoundException.class,
                                ex -> assertThat(ex.getErrorCode()).isEqualTo("ACCOUNT_NOT_FOUND"));
            }

            verify(idempotency, times(3)).release(9L);
            verify(transactions, never()).create(any());
            verify(accountGateway, never()).transfer(any());
        }

        @Test
        void accountServiceUnreachableBeforeStart_is503_andFreesTheKey() {
            keyIsNew();
            when(accountGateway.accountInfo(ACCOUNT)).thenThrow(new AccountServiceUnavailableException("HTTP 503"));

            assertThatThrownBy(() -> service.pay(USER, key, command))
                    .isInstanceOfSatisfying(com.ledgerpay.common.error.LedgerPayException.class, ex -> {
                        assertThat(ex.getErrorCode()).isEqualTo("SERVICE_UNAVAILABLE");
                        assertThat(ex.getStatus().value()).isEqualTo(503);
                    });

            verify(idempotency).release(9L);
        }

        @Test
        void limitViolation_freesTheKey_andNeverCallsTransfer() {
            keyIsNew();
            when(accountGateway.accountInfo(ACCOUNT)).thenReturn(Optional.of(ownAccount));
            when(transactions.create(any())).thenThrow(new BusinessRuleException("DAILY_LIMIT_EXCEEDED", "too much"));

            assertThatThrownBy(() -> service.pay(USER, key, command)).isInstanceOf(BusinessRuleException.class);

            verify(idempotency).release(9L);
            verify(accountGateway, never()).transfer(any());
        }

        @Test
        void get_hidesOtherPeoplesPayments() {
            Payment payment = processingPayment();
            when(payments.findByPublicId(payment.getPublicId())).thenReturn(Optional.of(payment));

            assertThat(service.get(payment.getPublicId(), USER).id()).isEqualTo(payment.getPublicId());
            assertThatThrownBy(() -> service.get(payment.getPublicId(), UUID.randomUUID()))
                    .isInstanceOf(NotFoundException.class).hasMessage("Payment not found");
        }

        @Test
        void list_usesTheStatusFilterOnlyWhenGiven() {
            when(payments.findByPayerUserIdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(eq(USER), any(), any(), any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(processingPayment()), Pageable.ofSize(20), 1));
            when(payments.findByPayerUserIdAndStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(eq(USER),
                    eq(PaymentStatus.FAILED), any(), any(), any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(), Pageable.ofSize(20), 0));

            PageResponse<PaymentView> all = service.list(USER, null, null, null, 0, 20);
            PageResponse<PaymentView> failed = service.list(USER, PaymentStatus.FAILED, NOW.minusSeconds(60), NOW, 0, 20);

            assertThat(all.totalElements()).isEqualTo(1);
            assertThat(all.content().get(0).status()).isEqualTo("PROCESSING");
            assertThat(failed.content()).isEmpty();
        }

        @Test
        void limits_showLimitUsedAndRemaining_neverNegative() {
            limitsAre("5000.00", "2000.00");
            when(transactions.usedToday(USER, "USD")).thenReturn(usd("1250.50"), usd("6000.00"));

            LimitsView normal = service.limits(USER, "USD");
            LimitsView over = service.limits(USER, "USD");

            assertThat(normal.dailyLimit()).isEqualTo(usd("5000.00"));
            assertThat(normal.usedToday()).isEqualTo(usd("1250.50"));
            assertThat(normal.remaining()).isEqualTo(usd("3749.50"));
            assertThat(over.remaining()).isEqualTo(usd("0"));
        }
    }
}
