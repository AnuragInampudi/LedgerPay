package com.ledgerpay.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

class LedgerPayJwtAuthenticationConverterTest {

    private final LedgerPayJwtAuthenticationConverter converter = new LedgerPayJwtAuthenticationConverter();

    /** A Jwt object built by hand. No signature is involved: verifying it is not this class's job. */
    private static Jwt.Builder jwt() {
        return Jwt.withTokenValue("token").header("alg", "RS256").subject("user-42");
    }

    private static List<String> authoritiesOf(AbstractAuthenticationToken token) {
        return token.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
    }

    @Test
    void rolesClaim_becomesRoleAuthorities() {
        AbstractAuthenticationToken token = converter.convert(jwt().claim("roles", List.of("CUSTOMER", "ADMIN")).build());

        assertThat(authoritiesOf(token)).containsExactly("ROLE_CUSTOMER", "ROLE_ADMIN");
    }

    @Test
    void scopeClaimAsString_becomesScopeAuthorities() {
        AbstractAuthenticationToken token = converter.convert(jwt().claim("scope", "internal  reports").build());

        assertThat(authoritiesOf(token)).containsExactly("SCOPE_internal", "SCOPE_reports");
    }

    @Test
    void scopeClaimAsArray_becomesScopeAuthorities() {
        AbstractAuthenticationToken token = converter.convert(jwt().claim("scope", List.of("internal")).build());

        assertThat(authoritiesOf(token)).containsExactly("SCOPE_internal");
    }

    @Test
    void rolesAndScope_areCombined() {
        AbstractAuthenticationToken token =
                converter.convert(jwt().claim("roles", List.of("ADMIN")).claim("scope", "internal").build());

        assertThat(authoritiesOf(token)).containsExactly("ROLE_ADMIN", "SCOPE_internal");
    }

    @Test
    void noRolesAndNoScope_givesNoAuthorities() {
        AbstractAuthenticationToken token = converter.convert(jwt().build());

        assertThat(token.getAuthorities()).isEmpty();
    }

    @Test
    void blankScopeOrUnexpectedType_isIgnored() {
        assertThat(converter.convert(jwt().claim("scope", "  ").build()).getAuthorities()).isEmpty();
        assertThat(converter.convert(jwt().claim("scope", 42).build()).getAuthorities()).isEmpty();
    }

    @Test
    void principalName_isTheSubjectClaim() {
        AbstractAuthenticationToken token = converter.convert(jwt().build());

        assertThat(token.getName()).isEqualTo("user-42");
        assertThat(token.isAuthenticated()).isTrue();
    }
}
