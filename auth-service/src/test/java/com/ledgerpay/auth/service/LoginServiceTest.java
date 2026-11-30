package com.ledgerpay.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.ledgerpay.auth.domain.AuthErrors.AccountDisabledException;
import com.ledgerpay.auth.domain.AuthErrors.AccountLockedException;
import com.ledgerpay.auth.domain.AuthErrors.InvalidCredentialsException;
import com.ledgerpay.auth.domain.Role;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.repository.UserRepository;
import com.ledgerpay.auth.service.JwtTokenService.IssuedToken;
import com.ledgerpay.auth.support.MutableClock;

/**
 * Unit test with Mockito: the collaborators that need a database or keys are replaced by mocks,
 * so only LoginService's own decisions are tested. The password encoder is real (cheap strength)
 * because "does the password match" is the heart of the matter.
 */
@ExtendWith(MockitoExtension.class)
class LoginServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final String PASSWORD = "CorrectHorse9Battery";

    @Mock
    private UserRepository userRepository;
    @Mock
    private LoginAttemptService loginAttemptService;
    @Mock
    private JwtTokenService jwtTokenService;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
    private final MutableClock clock = new MutableClock(NOW);

    private LoginService loginService;
    private User user;

    @BeforeEach
    void setUp() {
        loginService = new LoginService(userRepository, passwordEncoder, loginAttemptService, jwtTokenService, clock);
        user = User.register("sai@example.com", passwordEncoder.encode(PASSWORD), "Sai Example", Set.of(Role.CUSTOMER));
    }

    private void userExists() {
        when(userRepository.findByEmail("sai@example.com")).thenReturn(Optional.of(user));
    }

    @Test
    void correctPassword_returnsATokenAndRecordsSuccess() {
        userExists();
        IssuedToken token = new IssuedToken("jwt", 900);
        when(jwtTokenService.issueUserToken(user)).thenReturn(token);

        IssuedToken result = loginService.login("sai@example.com", PASSWORD);

        assertThat(result).isSameAs(token);
        verify(loginAttemptService).recordSuccess(user.getPublicId());
        verify(loginAttemptService, never()).recordFailure(any());
    }

    @Test
    @DisplayName("the e-mail is matched case-insensitively and ignoring surrounding spaces")
    void emailIsNormalisedBeforeLookup() {
        userExists();
        when(jwtTokenService.issueUserToken(user)).thenReturn(new IssuedToken("jwt", 900));

        loginService.login("  Sai@Example.COM ", PASSWORD);

        verify(userRepository).findByEmail("sai@example.com");
    }

    @Test
    void wrongPassword_recordsTheFailureAndGivesNoToken() {
        userExists();

        assertThatThrownBy(() -> loginService.login("sai@example.com", "WrongPassword123"))
                .isInstanceOf(InvalidCredentialsException.class);

        verify(loginAttemptService).recordFailure(user.getPublicId());
        verify(jwtTokenService, never()).issueUserToken(any());
    }

    @Test
    @DisplayName("an unknown e-mail gives exactly the same error as a wrong password")
    void unknownEmail_looksLikeAWrongPassword() {
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loginService.login("nobody@example.com", PASSWORD))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage(new InvalidCredentialsException().getMessage());

        verify(loginAttemptService, never()).recordFailure(any());
    }

    @Test
    @DisplayName("while locked, even the correct password is refused and nothing is recorded")
    void lockedAccount_isRefusedWithoutCheckingThePassword() {
        userExists();
        for (int i = 0; i < 5; i++) {
            user.recordFailedLogin(NOW, 5, Duration.ofMinutes(15));
        }

        assertThatThrownBy(() -> loginService.login("sai@example.com", PASSWORD))
                .isInstanceOf(AccountLockedException.class)
                .hasMessageContaining(NOW.plus(Duration.ofMinutes(15)).toString());

        verify(loginAttemptService, never()).recordFailure(any());
        verify(loginAttemptService, never()).recordSuccess(any());
    }

    @Test
    void afterTheLockWindow_theCorrectPasswordWorksAgain() {
        userExists();
        for (int i = 0; i < 5; i++) {
            user.recordFailedLogin(NOW, 5, Duration.ofMinutes(15));
        }
        when(jwtTokenService.issueUserToken(user)).thenReturn(new IssuedToken("jwt", 900));

        clock.advance(Duration.ofMinutes(15));

        assertThat(loginService.login("sai@example.com", PASSWORD).value()).isEqualTo("jwt");
        verify(loginAttemptService).recordSuccess(eq(user.getPublicId()));
    }

    @Test
    void disabledAccount_withCorrectPassword_isRefused() {
        userExists();
        user.disable();

        assertThatThrownBy(() -> loginService.login("sai@example.com", PASSWORD))
                .isInstanceOf(AccountDisabledException.class);

        verify(jwtTokenService, never()).issueUserToken(any());
    }

    @Test
    @DisplayName("a disabled account with a WRONG password does not reveal that it is disabled")
    void disabledAccount_withWrongPassword_looksLikeAnyOtherFailure() {
        userExists();
        user.disable();

        assertThatThrownBy(() -> loginService.login("sai@example.com", "WrongPassword123"))
                .isInstanceOf(InvalidCredentialsException.class);
    }
}
