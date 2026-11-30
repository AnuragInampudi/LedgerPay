package com.ledgerpay.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.ledgerpay.common.money.Money;
import com.ledgerpay.payment.domain.LimitRule.LimitContext;
import com.ledgerpay.payment.domain.LimitRule.LimitViolation;

/** Pure unit tests of payment-service's rules: no Spring, no database, no network. */
class PaymentDomainTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private static Money usd(String amount) {
        return Money.of(amount, "USD");
    }

    private static Payment newPayment() {
        return Payment.initiate(UUID.randomUUID(), UUID.randomUUID(), "********1236", "223456781235",
                usd("250.00"), "rent");
    }

    @Nested
    @DisplayName("PaymentStateMachine")
    class StateMachine {

        @ParameterizedTest(name = "{0} -> {1} is allowed")
        @CsvSource({
            "INITIATED, PROCESSING",
            "PROCESSING, COMPLETED",
            "PROCESSING, FAILED",
            "PROCESSING, PENDING_VERIFICATION",
            "PENDING_VERIFICATION, COMPLETED",
            "PENDING_VERIFICATION, FAILED"
        })
        void legalTransitions(PaymentStatus from, PaymentStatus to) {
            assertThat(PaymentStateMachine.canTransition(from, to)).isTrue();
            PaymentStateMachine.requireTransition(from, to); // does not throw
        }

        @ParameterizedTest(name = "{0} -> {1} is refused")
        @CsvSource({
            // nothing may skip PROCESSING
            "INITIATED, COMPLETED",
            "INITIATED, FAILED",
            "INITIATED, PENDING_VERIFICATION",
            // no going back
            "PROCESSING, INITIATED",
            "PENDING_VERIFICATION, PROCESSING",
            "PENDING_VERIFICATION, INITIATED",
            // terminal states never change
            "COMPLETED, FAILED",
            "COMPLETED, PROCESSING",
            "COMPLETED, PENDING_VERIFICATION",
            "FAILED, COMPLETED",
            "FAILED, PROCESSING",
            // a state is not a transition to itself
            "PROCESSING, PROCESSING",
            "COMPLETED, COMPLETED"
        })
        void illegalTransitions(PaymentStatus from, PaymentStatus to) {
            assertThat(PaymentStateMachine.canTransition(from, to)).isFalse();
            assertThatThrownBy(() -> PaymentStateMachine.requireTransition(from, to))
                    .isInstanceOf(IllegalPaymentTransitionException.class)
                    .hasMessageContaining(from.name()).hasMessageContaining(to.name());
        }

        @ParameterizedTest
        @EnumSource(value = PaymentStatus.class, names = {"COMPLETED", "FAILED"})
        void completedAndFailed_areTerminal(PaymentStatus status) {
            assertThat(status.isTerminal()).isTrue();
            assertThat(status.allowedNext()).isEmpty();
        }

        @ParameterizedTest
        @EnumSource(value = PaymentStatus.class, names = {"INITIATED", "PROCESSING", "PENDING_VERIFICATION"})
        void otherStates_areNotTerminal(PaymentStatus status) {
            assertThat(status.isTerminal()).isFalse();
        }

        @ParameterizedTest(name = "{0} counts towards the daily limit: {1}")
        @CsvSource({"COMPLETED, true", "PROCESSING, true", "PENDING_VERIFICATION, true", "FAILED, false", "INITIATED, false"})
        void whichStatusesUseUpTheDailyLimit(PaymentStatus status, boolean expected) {
            assertThat(status.countsTowardsDailyLimit()).isEqualTo(expected);
        }
    }

    @Nested
    @DisplayName("Payment")
    class PaymentLifecycle {

        @Test
        void initiate_startsInInitiated_andTheLedgerReferenceIsThePublicId() {
            Payment payment = newPayment();

            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.INITIATED);
            assertThat(payment.getLedgerReference()).isEqualTo(payment.getPublicId().toString());
            assertThat(payment.amount()).isEqualTo(usd("250.00"));
            assertThat(payment.getAttempts()).isZero();
        }

        @Test
        void happyPath_initiatedProcessingCompleted() {
            Payment payment = newPayment();

            payment.startProcessing();
            payment.complete();

            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
            assertThat(payment.getFailureCode()).isNull();
        }

        @Test
        void fail_keepsCodeAndReason() {
            Payment payment = newPayment();
            payment.startProcessing();

            payment.fail("INSUFFICIENT_FUNDS", "Account ********1236 has insufficient funds for this transfer");

            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
            assertThat(payment.getFailureCode()).isEqualTo("INSUFFICIENT_FUNDS");
            assertThat(payment.getFailureReason()).contains("insufficient funds");
        }

        @Test
        void unknownOutcome_parksThePaymentForVerification_thenItCanStillComplete() {
            Payment payment = newPayment();
            payment.startProcessing();

            payment.markPendingVerification(NOW.plusSeconds(30));
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING_VERIFICATION);
            assertThat(payment.getNextVerificationAt()).isEqualTo(NOW.plusSeconds(30));

            payment.recordVerificationAttempt(NOW.plusSeconds(60));
            assertThat(payment.getAttempts()).isEqualTo(1);
            assertThat(payment.getNextVerificationAt()).isEqualTo(NOW.plusSeconds(60));

            payment.complete();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
            assertThat(payment.getNextVerificationAt()).isNull();
        }

        @Test
        @DisplayName("a completed payment can never be changed")
        void terminalPayment_isImmutable() {
            Payment payment = newPayment();
            payment.startProcessing();
            payment.complete();

            assertThatThrownBy(() -> payment.fail("X", "y")).isInstanceOf(IllegalPaymentTransitionException.class);
            assertThatThrownBy(payment::startProcessing).isInstanceOf(IllegalPaymentTransitionException.class);
            assertThatThrownBy(() -> payment.markPendingVerification(NOW)).isInstanceOf(IllegalPaymentTransitionException.class);
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        }

        @Test
        void completingStraightFromInitiated_isRefused() {
            assertThatThrownBy(() -> newPayment().complete()).isInstanceOf(IllegalPaymentTransitionException.class);
        }

        @Test
        void equality_isBasedOnThePublicId_andOwnership() {
            Payment payment = newPayment();

            assertThat(payment).isEqualTo(payment).isNotEqualTo(newPayment()).isNotEqualTo(null);
            assertThat(payment.isPaidBy(payment.getPayerUserId())).isTrue();
            assertThat(payment.isPaidBy(UUID.randomUUID())).isFalse();
        }
    }

    @Nested
    @DisplayName("LimitRule strategies")
    class Limits {

        private final LimitProperties limits = new LimitProperties(new BigDecimal("5000.00"), new BigDecimal("2000.00"));

        private LimitContext context(String amount, String usedToday) {
            return new LimitContext(usd(amount), usd(usedToday), limits, "123456781236", "223456781235");
        }

        @ParameterizedTest(name = "used {1} + new {0}: allowed = {2}")
        @CsvSource({
            "1000.00, 3999.99, true",
            "1000.00, 4000.00, true",   // exactly the limit is still allowed
            "1000.00, 4000.01, false",
            "0.01,    5000.00, false",
            "5000.00, 0.00,    true"
        })
        void dailyAmountLimit(String amount, String usedToday, boolean allowed) {
            Optional<LimitViolation> violation = new DailyAmountLimitRule().check(context(amount, usedToday));

            assertThat(violation.isEmpty()).isEqualTo(allowed);
            violation.ifPresent(v -> {
                assertThat(v.errorCode()).isEqualTo("DAILY_LIMIT_EXCEEDED");
                assertThat(v.message()).contains("5000.00");
            });
        }

        @ParameterizedTest(name = "single transfer of {0}: allowed = {1}")
        @CsvSource({"1999.99, true", "2000.00, true", "2000.01, false"})
        void singleTransferMax(String amount, boolean allowed) {
            Optional<LimitViolation> violation = new SingleTransferMaxRule().check(context(amount, "0.00"));

            assertThat(violation.isEmpty()).isEqualTo(allowed);
            violation.ifPresent(v -> assertThat(v.errorCode()).isEqualTo("SINGLE_TRANSFER_LIMIT_EXCEEDED"));
        }

        @Test
        void selfTransfer_isRefused_otherDestinationIsFine() {
            LimitContext toSelf = new LimitContext(usd("1.00"), usd("0.00"), limits, "123456781236", "123456781236");

            assertThat(new SelfTransferRule().check(toSelf)).map(LimitViolation::errorCode).contains("SELF_TRANSFER_NOT_ALLOWED");
            assertThat(new SelfTransferRule().check(context("1.00", "0.00"))).isEmpty();
        }

        @Test
        @DisplayName("LimitRules reports the FIRST rule that is violated, in the order the rules were given")
        void limitRules_runAllStrategiesInOrder() {
            LimitRules rules = new LimitRules(List.of(new SelfTransferRule(), new SingleTransferMaxRule(), new DailyAmountLimitRule()));

            assertThat(rules.firstViolation(context("100.00", "0.00"))).isEmpty();
            // 2500 breaks the single-transfer rule; with 4000 used it would break the daily rule too
            assertThat(rules.firstViolation(context("2500.00", "4000.00")))
                    .map(LimitViolation::errorCode).contains("SINGLE_TRANSFER_LIMIT_EXCEEDED");
            assertThat(rules.firstViolation(context("1500.00", "4000.00")))
                    .map(LimitViolation::errorCode).contains("DAILY_LIMIT_EXCEEDED");
        }

        @Test
        @DisplayName("Open/Closed: a new rule is added without touching the existing ones")
        void aNewRuleCanBePluggedIn() {
            LimitRule noPaymentsOfExactly13 = ctx -> ctx.amount().amount().compareTo(new BigDecimal("13")) == 0
                    ? Optional.of(new LimitViolation("UNLUCKY_AMOUNT", "13 is not allowed"))
                    : Optional.empty();
            LimitRules rules = new LimitRules(List.of(new DailyAmountLimitRule(), noPaymentsOfExactly13));

            assertThat(rules.firstViolation(context("13.00", "0.00"))).map(LimitViolation::errorCode).contains("UNLUCKY_AMOUNT");
        }
    }

    @Nested
    @DisplayName("RequestHasher")
    class Hashing {

        private final UUID source = UUID.fromString("11111111-1111-1111-1111-111111111111");

        private String hash(String amount, String currency, String description) {
            return RequestHasher.hash(source, "223456781235", amount, currency, description);
        }

        @Test
        void hash_isA64CharacterHexSha256_andIsStable() {
            String first = hash("250.00", "USD", "rent");

            assertThat(first).hasSize(64).matches("[0-9a-f]+");
            assertThat(hash("250.00", "USD", "rent")).isEqualTo(first);
        }

        @Test
        @DisplayName("requests that mean the same thing hash the same (canonical form)")
        void equivalentRequests_haveTheSameHash() {
            String canonical = hash("250.00", "USD", "rent");

            assertThat(hash("250", "USD", "rent")).isEqualTo(canonical);
            assertThat(hash("250.0", "usd", " rent ")).isEqualTo(canonical);
            assertThat(hash("250.00", "USD", null)).isEqualTo(hash("250.00", "USD", ""));
        }

        @Test
        void anyRealDifference_changesTheHash() {
            String base = hash("250.00", "USD", "rent");

            assertThat(hash("250.01", "USD", "rent")).isNotEqualTo(base);
            assertThat(hash("250.00", "EUR", "rent")).isNotEqualTo(base);
            assertThat(hash("250.00", "USD", "food")).isNotEqualTo(base);
            assertThat(RequestHasher.hash(UUID.randomUUID(), "223456781235", "250.00", "USD", "rent")).isNotEqualTo(base);
            assertThat(RequestHasher.hash(source, "323456781234", "250.00", "USD", "rent")).isNotEqualTo(base);
        }

        @Test
        @DisplayName("a value cannot spill into the next field (\"ab\"+\"c\" differs from \"a\"+\"bc\")")
        void fieldBoundaries_arePartOfTheHash() {
            assertThat(RequestHasher.hash(source, "223456781235", "1", "USD", "23"))
                    .isNotEqualTo(RequestHasher.hash(source, "223456781235", "12", "USD", "3"));
        }
    }

    @Nested
    @DisplayName("IdempotencyRecord")
    class Idempotency {

        @Test
        void newRecord_isInProgress_andExpiresAfter24Hours() {
            IdempotencyRecord record = IdempotencyRecord.start(UUID.randomUUID(), UUID.randomUUID(), "hash", NOW, Duration.ofHours(24));

            assertThat(record.isCompleted()).isFalse();
            assertThat(record.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
            assertThat(record.matches("hash")).isTrue();
            assertThat(record.matches("other")).isFalse();
        }

        @Test
        void complete_storesTheResponseForReplay() {
            IdempotencyRecord record = IdempotencyRecord.start(UUID.randomUUID(), UUID.randomUUID(), "hash", NOW, Duration.ofHours(24));
            UUID paymentId = UUID.randomUUID();

            record.complete(201, "{\"status\":\"COMPLETED\"}", paymentId);

            assertThat(record.isCompleted()).isTrue();
            assertThat(record.getResponseStatus()).isEqualTo(201);
            assertThat(record.getResponseBody()).contains("COMPLETED");
            assertThat(record.getPaymentId()).isEqualTo(paymentId);
        }
    }
}
