package com.ledgerpay.auth.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.auth.api.AuthDtos.LoginRequest;
import com.ledgerpay.auth.api.AuthDtos.RegisterRequest;
import com.ledgerpay.auth.api.AuthDtos.RegisterResponse;
import com.ledgerpay.auth.api.AuthDtos.ServiceTokenResponse;
import com.ledgerpay.auth.api.AuthDtos.TokenResponse;
import com.ledgerpay.auth.api.AuthDtos.UserProfileResponse;
import com.ledgerpay.auth.domain.User;
import com.ledgerpay.auth.service.JwtTokenService;
import com.ledgerpay.auth.service.JwtTokenService.IssuedToken;
import com.ledgerpay.auth.service.LoginService;
import com.ledgerpay.auth.service.RegistrationService;
import com.ledgerpay.auth.service.UserService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * HTTP endpoints for sign-up, login and tokens.
 *
 * <p>A controller only translates: HTTP in, call a service, HTTP out. It contains no business
 * rules and never touches a repository.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication")
public class AuthController {

    private final RegistrationService registrationService;
    private final LoginService loginService;
    private final UserService userService;
    private final JwtTokenService jwtTokenService;

    public AuthController(RegistrationService registrationService, LoginService loginService,
                          UserService userService, JwtTokenService jwtTokenService) {
        this.registrationService = registrationService;
        this.loginService = loginService;
        this.userService = userService;
        this.jwtTokenService = jwtTokenService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a new customer")
    public RegisterResponse register(@Valid @RequestBody RegisterRequest request) {
        User user = registrationService.registerCustomer(request.email(), request.password(), request.fullName());
        return new RegisterResponse(user.getPublicId(), user.getEmail());
    }

    @PostMapping("/login")
    @Operation(summary = "Log in with e-mail and password, receive an access token")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        IssuedToken token = loginService.login(request.email(), request.password());
        return TokenResponse.bearer(token.value(), token.expiresInSeconds());
    }

    /**
     * {@code Authentication} is filled in by Spring Security from the verified JWT.
     * Its name is the token's {@code sub} claim: the user's public ID.
     */
    @GetMapping("/me")
    @Operation(summary = "The logged-in user's profile", security = @SecurityRequirement(name = "bearer-jwt"))
    public UserProfileResponse me(Authentication authentication) {
        User user = userService.getByPublicId(UUID.fromString(authentication.getName()));
        List<String> roles = user.getRoles().stream().map(Enum::name).sorted().toList();
        return new UserProfileResponse(user.getPublicId(), user.getEmail(), user.getFullName(), roles);
    }

    /**
     * For other LedgerPay services, not for people. By the time this method runs, the dedicated
     * security filter chain has already checked the client ID and secret sent with HTTP Basic;
     * {@code authentication} is that client, and its authorities are its scopes.
     */
    @PostMapping("/service-token")
    @Operation(summary = "Exchange service client credentials (HTTP Basic) for a short-lived internal token",
            security = @SecurityRequirement(name = "service-client-basic"))
    public ServiceTokenResponse serviceToken(Authentication authentication) {
        List<String> scopes = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith("SCOPE_"))
                .map(authority -> authority.substring("SCOPE_".length()))
                .toList();
        IssuedToken token = jwtTokenService.issueServiceToken(authentication.getName(), scopes);
        return new ServiceTokenResponse(token.value(), token.expiresInSeconds());
    }
}
