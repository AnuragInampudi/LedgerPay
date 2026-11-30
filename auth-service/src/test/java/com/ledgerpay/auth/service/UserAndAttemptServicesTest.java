package com.ledgerpay.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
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
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.ledgerpay.auth.config.AuthProperties.LockoutProperties;
import com.ledgerpay.auth.domain.AuthErrors.EmailAlreadyRegisteredException;
import com.ledgerpay.auth.domain.AuthErrors.UserNotFoundException;
import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.ServiceClient;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.domain.UserStatus;
import com.ledgerpay.auth.messaging.OutboxService;
import com.ledgerpay.auth.repository.ServiceClientRepository;
import com.ledgerpay.auth.repository.UserRepository;
import com.ledgerpay.auth.support.MutableClock;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.LedgerPayEvent;
import com.ledgerpay.events.UserRegistered;

/** Mockito unit tests of the small services around users. No Spring, no database. */
@ExtendWith(MockitoExtension.class)
class UserAndAttemptServicesTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    @Mock
    private UserRepository userRepository;
    @Mock
    private OutboxService outboxService;
    @Mock
    private ServiceClientRepository serviceClientRepository;

    private final MutableClock clock = new MutableClock(NOW);

    private static User customer() {
        return User.register("sai@example.com", "hash", "Sai Example", Set.of(Role.CUSTOMER));
    }

    @Nested
    @DisplayName("UserService")
    class UserServiceTests {

        private UserService userService;

        @BeforeEach
        void setUp() {
            userService = new UserService(userRepository, outboxService, clock);
        }

        @Test
        void createUser_savesTheUserAndEnqueuesUserRegistered() {
            when(userRepository.existsByEmail("sai@example.com")).thenReturn(false);
            // return whatever entity the service asked us to save
            when(userRepository.saveAndFlush(any(User.class))).thenAnswer(call -> call.getArgument(0));

            User created = userService.createUser(" Sai@Example.com", "hash", "Sai Example", Set.of(Role.CUSTOMER));

            assertThat(created.getEmail()).isEqualTo("sai@example.com");
            assertThat(created.getRoles()).containsExactly(Role.CUSTOMER);

            // ArgumentCaptor grabs the argument the mock was called with, so we can inspect it
            ArgumentCaptor<LedgerPayEvent> event = ArgumentCaptor.forClass(LedgerPayEvent.class);
            verify(outboxService).enqueue(event.capture(), eq(Destinations.USER_EVENTS), eq("User"),
                    eq(created.getPublicId().toString()));
            assertThat(event.getValue()).isInstanceOfSatisfying(UserRegistered.class, registered -> {
                assertThat(registered.userId()).isEqualTo(created.getPublicId());
                assertThat(registered.email()).isEqualTo("sai@example.com");
                assertThat(registered.fullName()).isEqualTo("Sai Example");
                assertThat(registered.occurredAt()).isEqualTo(NOW);
                assertThat(registered.eventId()).isNotNull();
            });
        }

        @Test
        void createUser_existingEmail_throwsConflictAndSavesNothing() {
            when(userRepository.existsByEmail("sai@example.com")).thenReturn(true);

            assertThatThrownBy(() -> userService.createUser("sai@example.com", "hash", "Sai", Set.of(Role.CUSTOMER)))
                    .isInstanceOf(EmailAlreadyRegisteredException.class);

            verify(userRepository, never()).saveAndFlush(any());
            verify(outboxService, never()).enqueue(any(), any(), any(), any());
        }

        @Test
        @DisplayName("two simultaneous registrations: the unique constraint decides, and the loser gets a 409 too")
        void createUser_uniqueConstraintViolation_isTranslatedToConflict() {
            when(userRepository.existsByEmail("sai@example.com")).thenReturn(false);
            when(userRepository.saveAndFlush(any(User.class)))
                    .thenThrow(new DataIntegrityViolationException("ORA-00001: unique constraint violated"));

            assertThatThrownBy(() -> userService.createUser("sai@example.com", "hash", "Sai", Set.of(Role.CUSTOMER)))
                    .isInstanceOf(EmailAlreadyRegisteredException.class);

            verify(outboxService, never()).enqueue(any(), any(), any(), any());
        }

        @Test
        void getByPublicId_unknownUser_throwsNotFound() {
            UUID id = UUID.randomUUID();
            when(userRepository.findByPublicId(id)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.getByPublicId(id)).isInstanceOf(UserNotFoundException.class);
        }

        @Test
        void getByPublicId_knownUser_isReturned() {
            User user = customer();
            when(userRepository.findByPublicId(user.getPublicId())).thenReturn(Optional.of(user));

            assertThat(userService.getByPublicId(user.getPublicId())).isSameAs(user);
        }

        @Test
        void unlock_reactivatesALockedUser() {
            User user = customer();
            for (int i = 0; i < 5; i++) {
                user.recordFailedLogin(NOW, 5, Duration.ofMinutes(15));
            }
            when(userRepository.findByPublicId(user.getPublicId())).thenReturn(Optional.of(user));

            userService.unlock(user.getPublicId());

            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        }

        @Test
        void unlock_unknownUser_throwsNotFound() {
            UUID id = UUID.randomUUID();
            when(userRepository.findByPublicId(id)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.unlock(id)).isInstanceOf(UserNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("RegistrationService")
    class RegistrationServiceTests {

        @Test
        @DisplayName("the password is hashed before it is handed on, and sign-up always gives CUSTOMER")
        void registerCustomer_hashesThePassword() {
            BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
            UserService userService = new UserService(userRepository, outboxService, clock);
            when(userRepository.saveAndFlush(any(User.class))).thenAnswer(call -> call.getArgument(0));

            User created = new RegistrationService(encoder, userService)
                    .registerCustomer("sai@example.com", "CorrectHorse9Battery", "Sai Example");

            assertThat(created.getPasswordHash()).isNotEqualTo("CorrectHorse9Battery").startsWith("$2");
            assertThat(encoder.matches("CorrectHorse9Battery", created.getPasswordHash())).isTrue();
            assertThat(created.getRoles()).containsExactly(Role.CUSTOMER);
        }
    }

    @Nested
    @DisplayName("LoginAttemptService")
    class LoginAttemptServiceTests {

        private LoginAttemptService attempts;
        private User user;

        @BeforeEach
        void setUp() {
            attempts = new LoginAttemptService(userRepository, new LockoutProperties(5, Duration.ofMinutes(15)), clock);
            user = customer();
            when(userRepository.findByPublicId(user.getPublicId())).thenReturn(Optional.of(user));
        }

        @Test
        void fiveFailures_lockTheUserForFifteenMinutes() {
            for (int i = 0; i < 5; i++) {
                attempts.recordFailure(user.getPublicId());
            }

            assertThat(user.getStatus()).isEqualTo(UserStatus.LOCKED);
            assertThat(user.getLockedUntil()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        }

        @Test
        void success_resetsTheCounter() {
            attempts.recordFailure(user.getPublicId());
            attempts.recordFailure(user.getPublicId());

            attempts.recordSuccess(user.getPublicId());

            assertThat(user.getFailedLoginCount()).isZero();
        }

        @Test
        @DisplayName("a failure after an expired lock starts a new count instead of locking again at once")
        void failureAfterExpiredLock_startsFresh() {
            for (int i = 0; i < 5; i++) {
                attempts.recordFailure(user.getPublicId());
            }
            clock.advance(Duration.ofMinutes(16));

            attempts.recordFailure(user.getPublicId());

            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.getFailedLoginCount()).isEqualTo(1);
        }

        @Test
        void successAfterExpiredLock_reactivatesTheUser() {
            for (int i = 0; i < 5; i++) {
                attempts.recordFailure(user.getPublicId());
            }
            clock.advance(Duration.ofMinutes(16));

            attempts.recordSuccess(user.getPublicId());

            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.getLockedUntil()).isNull();
        }
    }

    @Nested
    @DisplayName("ServiceClientDetailsService")
    class ServiceClientDetailsServiceTests {

        private ServiceClientDetailsService service;

        @BeforeEach
        void setUp() {
            service = new ServiceClientDetailsService(serviceClientRepository);
        }

        @Test
        void knownClient_isReturnedWithItsHashAndScopesAsAuthorities() {
            ServiceClient client = ServiceClient.create("payment-service", "bcrypt-hash", "internal  reports", NOW);
            when(serviceClientRepository.findByClientId("payment-service")).thenReturn(Optional.of(client));

            UserDetails details = service.loadUserByUsername("payment-service");

            assertThat(details.getUsername()).isEqualTo("payment-service");
            assertThat(details.getPassword()).isEqualTo("bcrypt-hash");
            assertThat(details.getAuthorities()).extracting("authority")
                    .containsExactlyInAnyOrder("SCOPE_internal", "SCOPE_reports");
        }

        @Test
        void unknownClient_isRejected() {
            when(serviceClientRepository.findByClientId("nobody")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.loadUserByUsername("nobody")).isInstanceOf(UsernameNotFoundException.class);
        }

        @Test
        void disabledClient_isRejectedLikeAnUnknownOne() {
            ServiceClient client = ServiceClient.create("payment-service", "bcrypt-hash", "internal", NOW);
            client.disable();
            when(serviceClientRepository.findByClientId("payment-service")).thenReturn(Optional.of(client));

            assertThatThrownBy(() -> service.loadUserByUsername("payment-service"))
                    .isInstanceOf(UsernameNotFoundException.class);
        }
    }
}
