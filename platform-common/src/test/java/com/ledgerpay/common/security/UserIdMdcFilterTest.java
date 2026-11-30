package com.ledgerpay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import com.ledgerpay.common.logging.MdcKeys;

import jakarta.servlet.FilterChain;

class UserIdMdcFilterTest {

    private final UserIdMdcFilter filter = new UserIdMdcFilter();
    private final AtomicReference<String> seenInsideChain = new AtomicReference<>();
    private final FilterChain capturingChain = (req, res) -> seenInsideChain.set(MDC.get(MdcKeys.USER_ID));

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void runFilter() throws Exception {
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), capturingChain);
    }

    @Test
    void authenticatedUser_idIsInMdcDuringTheRequestOnly() throws Exception {
        SecurityContextHolder.getContext()
                .setAuthentication(new TestingAuthenticationToken("user-42", "n/a", "ROLE_CUSTOMER"));

        runFilter();

        assertThat(seenInsideChain.get()).isEqualTo("user-42");
        assertThat(MDC.get(MdcKeys.USER_ID)).isNull();
    }

    @Test
    void nobodyLoggedIn_nothingIsPutInMdc() throws Exception {
        runFilter();

        assertThat(seenInsideChain.get()).isNull();
    }

    @Test
    void anonymousUser_nothingIsPutInMdc() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));

        runFilter();

        assertThat(seenInsideChain.get()).isNull();
    }

    @Test
    void notYetAuthenticatedToken_nothingIsPutInMdc() throws Exception {
        // the two-argument constructor creates a token with authenticated = false
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user-42", "n/a"));

        runFilter();

        assertThat(seenInsideChain.get()).isNull();
    }
}
