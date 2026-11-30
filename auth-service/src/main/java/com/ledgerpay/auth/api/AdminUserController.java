package com.ledgerpay.auth.api;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.auth.service.UserService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Endpoints for administrators.
 *
 * <p>Two layers protect them ("defence in depth"): the URL rule in {@code SecurityConfig}
 * ({@code /api/v1/admin/**} needs ADMIN) and {@code @PreAuthorize} here. If someone later adds
 * an admin method under a different URL, the annotation still protects it.
 */
@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "User administration")
@PreAuthorize("hasRole('ADMIN')")
public class AdminUserController {

    private final UserService userService;

    public AdminUserController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping("/{userId}/unlock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Unlock a user locked by failed logins", security = @SecurityRequirement(name = "bearer-jwt"))
    public void unlock(@PathVariable UUID userId) {
        userService.unlock(userId);
    }
}
