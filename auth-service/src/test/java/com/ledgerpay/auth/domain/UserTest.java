package com.ledgerpay.auth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Pure unit test: no Spring, no database. The lockout rules live in the entity itself. */
class UserTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private static User newCustomer() {
        return User.register("Sai@Example.com ", "hash", "Sai Example", Set.of(Role.CUSTOMER));
    }

    private static void failLogins(User user, int times, Instant at) {
        for (int i = 0; i < times; i++) {
            user.recordFailedLogin(at, MAX_ATTEMPTS, LOCK_DURATION);
        }
    }

    @Nested
    @DisplayName("registration")
    class Registration {

        @Test
        void register_createsAnActiveUserWithAPublicId() {
            User user = newCustomer();

            assertThat(user.getPublicId()).isNotNull();
            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.getFailedLoginCount()).isZero();
            assertThat(user.getRoles()).containsExactly(Role.CUSTOMER);
            assertThat(user.getFullName()).isEqualTo("Sai Example");
        }

        @Test
        @DisplayName("the e-mail is trimmed and lower-cased so Sai@x.com and sai@x.com are one account")
        void register_normalisesEmail() {
            assertThat(newCustomer().getEmail()).isEqualTo("sai@example.com");
        }

        @Test
        void twoRegistrations_getDifferentPublicIds() {
            assertThat(newCustomer().getPublicId()).isNotEqualTo(newCustomer().getPublicId());
        }
    }

    @Nested
    @DisplayName("login lockout")
    class Lockout {

        @Test
        void fourFailedLogins_doNotLock() {
            User user = newCustomer();

            failLogins(user, 4, NOW);

            assertThat(user.getFailedLoginCount()).isEqualTo(4);
            assertThat(user.isLockedAt(NOW)).isFalse();
            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        }

        @Test
        void fifthFailedLogin_locksForFifteenMinutes() {
            User user = newCustomer();

            failLogins(user, 5, NOW);

            assertThat(user.getStatus()).isEqualTo(UserStatus.LOCKED);
            assertThat(user.getLockedUntil()).isEqualTo(NOW.plus(LOCK_DURATION));
            assertThat(user.isLockedAt(NOW)).isTrue();
            assertThat(user.isLockedAt(NOW.plus(Duration.ofMinutes(14)))).isTrue();
        }

        @Test
        @DisplayName("the lock ends by itself when the window has passed")
        void lock_expiresAfterTheWindow() {
            User user = newCustomer();
            failLogins(user, 5, NOW);
            Instant afterWindow = NOW.plus(LOCK_DURATION);

            assertThat(user.isLockedAt(afterWindow)).isFalse();

            user.unlockIfLockExpired(afterWindow);

            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.getFailedLoginCount()).isZero();
            assertThat(user.getLockedUntil()).isNull();
        }

        @Test
        void unlockIfLockExpired_duringTheWindow_changesNothing() {
            User user = newCustomer();
            failLogins(user, 5, NOW);

            user.unlockIfLockExpired(NOW.plus(Duration.ofMinutes(1)));

            assertThat(user.getStatus()).isEqualTo(UserStatus.LOCKED);
        }

        @Test
        void successfulLogin_resetsTheFailureCounter() {
            User user = newCustomer();
            failLogins(user, 3, NOW);

            user.recordSuccessfulLogin();

            assertThat(user.getFailedLoginCount()).isZero();
        }

        @Test
        @DisplayName("after an expired lock, the user gets a fresh set of attempts")
        void afterExpiredLock_oneFailureDoesNotLockAgain() {
            User user = newCustomer();
            failLogins(user, 5, NOW);
            Instant later = NOW.plus(Duration.ofMinutes(20));
            user.unlockIfLockExpired(later);

            user.recordFailedLogin(later, MAX_ATTEMPTS, LOCK_DURATION);

            assertThat(user.getFailedLoginCount()).isEqualTo(1);
            assertThat(user.isLockedAt(later)).isFalse();
        }

        @Test
        void adminUnlock_reactivatesImmediately() {
            User user = newCustomer();
            failLogins(user, 5, NOW);

            user.unlock();

            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.isLockedAt(NOW)).isFalse();
            assertThat(user.getFailedLoginCount()).isZero();
        }

        @Test
        @DisplayName("unlock must not re-enable an account that an administrator disabled")
        void adminUnlock_doesNotEnableADisabledUser() {
            User user = newCustomer();
            user.disable();

            user.unlock();

            assertThat(user.getStatus()).isEqualTo(UserStatus.DISABLED);
            assertThat(user.isDisabled()).isTrue();
        }
    }

    @Nested
    @DisplayName("equals and hashCode")
    class Equality {

        @Test
        void sameObject_isEqual_differentUsers_areNot() {
            User first = newCustomer();
            User second = newCustomer();

            assertThat(first).isEqualTo(first).isNotEqualTo(second).isNotEqualTo(null).isNotEqualTo("user");
        }

        @Test
        @DisplayName("the hash code does not change when the user's data changes")
        void hashCode_isStableAcrossStateChanges() {
            User user = newCustomer();
            int before = user.hashCode();

            failLogins(user, 5, NOW);

            assertThat(user.hashCode()).isEqualTo(before);
        }
    }
}
