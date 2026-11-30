package com.ledgerpay.common.security;

import java.io.IOException;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.ledgerpay.common.logging.MdcKeys;
import com.ledgerpay.common.logging.MdcScope;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Adds the authenticated user's ID to the logging MDC, so log lines show who made the request.
 *
 * <p>It must run AFTER the filter that authenticates the request, otherwise there is nobody to
 * read. Each service places it explicitly in its security filter chain:
 * {@code http.addFilterAfter(new UserIdMdcFilter(), BearerTokenAuthenticationFilter.class)}.
 * That is why it is not registered as a bean by the auto-configuration.
 *
 * <p>The user ID is an opaque UUID, not personal data, so it may be logged unmasked.
 */
public class UserIdMdcFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try (MdcScope ignored = MdcScope.with(MdcKeys.USER_ID, currentUserId())) {
            filterChain.doFilter(request, response);
        }
    }

    /** Returns null (and MdcScope then sets nothing) when nobody is logged in. */
    private static String currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean loggedIn = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        return loggedIn ? authentication.getName() : null;
    }
}
