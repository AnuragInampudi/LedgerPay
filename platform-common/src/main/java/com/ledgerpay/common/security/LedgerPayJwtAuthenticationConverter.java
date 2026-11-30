package com.ledgerpay.common.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Turns a verified JWT into the {@code Authentication} object Spring Security works with.
 *
 * <p>By the time this runs, the signature, expiry, issuer and audience have already been checked.
 * This class only answers: "what is this caller allowed to do?"
 *
 * <ul>
 *   <li>claim {@code roles: ["CUSTOMER"]} becomes authority {@code ROLE_CUSTOMER},
 *       so {@code hasRole('CUSTOMER')} works;</li>
 *   <li>claim {@code scope: "internal"} becomes authority {@code SCOPE_internal},
 *       so {@code hasAuthority('SCOPE_internal')} works (service-to-service tokens);</li>
 *   <li>the principal name is the {@code sub} claim, i.e. the user ID.</li>
 * </ul>
 *
 * <p>Spring Security's default converter only understands {@code scope}; our user tokens carry
 * {@code roles}, which is why LedgerPay needs its own.
 */
public class LedgerPayJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    static final String ROLES_CLAIM = "roles";
    static final String SCOPE_CLAIM = "scope";

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        List<GrantedAuthority> authorities = new ArrayList<>();

        List<String> roles = jwt.getClaimAsStringList(ROLES_CLAIM);
        if (roles != null) {
            roles.forEach(role -> authorities.add(new SimpleGrantedAuthority("ROLE_" + role)));
        }
        scopes(jwt).forEach(scope -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope)));

        return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
    }

    /** The OAuth2 standard writes scopes as one space-separated string; some issuers send a JSON array. */
    private static List<String> scopes(Jwt jwt) {
        Object claim = jwt.getClaim(SCOPE_CLAIM);
        // Pattern matching for switch: each case tests the type and binds a typed variable.
        return switch (claim) {
            case String text when !text.isBlank() -> List.of(text.trim().split("\\s+"));
            case Collection<?> values -> values.stream().map(String::valueOf).toList();
            case null, default -> List.of();
        };
    }
}
