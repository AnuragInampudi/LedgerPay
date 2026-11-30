package com.ledgerpay.auth.service;

import java.util.List;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.auth.domain.ServiceClient;
import com.ledgerpay.auth.repository.ServiceClientRepository;

/**
 * Tells Spring Security how to look up a service client for HTTP Basic authentication on
 * {@code POST /api/v1/auth/service-token}.
 *
 * <p>{@link UserDetailsService} has one job: "given a user name, return the stored credentials".
 * Spring Security then compares the presented secret with the stored BCrypt hash itself.
 * For us the "user name" is the client ID and the "user" is another service.
 */
@Service
public class ServiceClientDetailsService implements UserDetailsService {

    private final ServiceClientRepository repository;

    public ServiceClientDetailsService(ServiceClientRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String clientId) {
        ServiceClient client = repository.findByClientId(clientId)
                .filter(ServiceClient::isEnabled)
                // Spring Security turns this into a generic "bad credentials" 401.
                .orElseThrow(() -> new UsernameNotFoundException("Unknown or disabled service client"));

        List<SimpleGrantedAuthority> authorities = client.scopeList().stream()
                .map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope))
                .toList();

        // Fully qualified: this is Spring Security's User, not our com.ledgerpay.auth.domain.User.
        return org.springframework.security.core.userdetails.User
                .withUsername(client.getClientId())
                .password(client.getSecretHash())
                .authorities(authorities)
                .build();
    }
}
