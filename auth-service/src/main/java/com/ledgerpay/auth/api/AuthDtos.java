package com.ledgerpay.auth.api;

import java.util.List;
import java.util.UUID;

import com.ledgerpay.auth.api.validation.StrongPassword;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request and response bodies of the auth API.
 *
 * <p>These records are the API contract. Entities never leave the service layer: an entity
 * returned from a controller would expose every column (including the password hash) and tie
 * the JSON shape to the database schema.
 *
 * <p>The records that carry a password or a token override {@code toString()}, because the
 * generated one prints every field and a stray {@code log.info("{}", request)} would write a
 * password into the log.
 */
public final class AuthDtos {

    private AuthDtos() {
        // holder for the nested records
    }

    public record RegisterRequest(
            @Schema(example = "sai@example.com")
            @NotBlank @Email @Size(max = 320) String email,

            @Schema(example = "CorrectHorse9Battery", description = "At least 12 characters with upper case, lower case and a digit")
            @StrongPassword String password,

            @Schema(example = "Sai Example")
            @NotBlank @Size(max = 200) String fullName) {

        @Override
        public String toString() {
            return "RegisterRequest[email=***, password=***, fullName=***]";
        }
    }

    public record RegisterResponse(UUID userId, String email) {
    }

    public record LoginRequest(
            @Schema(example = "sai@example.com") @NotBlank String email,
            @Schema(example = "CorrectHorse9Battery") @NotBlank String password) {

        @Override
        public String toString() {
            return "LoginRequest[email=***, password=***]";
        }
    }

    public record TokenResponse(
            String accessToken,
            @Schema(example = "Bearer") String tokenType,
            @Schema(description = "Lifetime in seconds", example = "900") long expiresIn) {

        public static TokenResponse bearer(String accessToken, long expiresIn) {
            return new TokenResponse(accessToken, "Bearer", expiresIn);
        }

        @Override
        public String toString() {
            return "TokenResponse[accessToken=***, tokenType=" + tokenType + ", expiresIn=" + expiresIn + "]";
        }
    }

    public record ServiceTokenResponse(String accessToken, long expiresIn) {

        @Override
        public String toString() {
            return "ServiceTokenResponse[accessToken=***, expiresIn=" + expiresIn + "]";
        }
    }

    public record UserProfileResponse(UUID userId, String email, String fullName, List<String> roles) {
    }
}
