package com.example.gateway.auth;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request and response bodies for {@link AuthController}. */
public final class AuthDtos {

    private AuthDtos() {
    }

    /** 72 is BCrypt's input limit; anything longer would be silently truncated. */
    public record RegisterRequest(
            @NotBlank(message = "email is required") @Email(message = "email must be a valid email address")
            @Size(max = 254, message = "email must be at most 254 characters") String email,
            @NotBlank(message = "password is required")
            @Size(min = 8, max = 72, message = "password must be 8-72 characters") String password) {
    }

    public record LoginRequest(
            @NotBlank(message = "email is required") String email,
            @NotBlank(message = "password is required") String password) {
    }

    public record UserResponse(UUID id, String email, Instant createdAt) {
    }

    /** {@code expiresIn} is in seconds, as in OAuth 2. */
    public record TokenResponse(String accessToken, String tokenType, long expiresIn) {
    }

    public record MeResponse(String id, String email, Instant tokenIssuedAt, Instant tokenExpiresAt) {
    }
}
