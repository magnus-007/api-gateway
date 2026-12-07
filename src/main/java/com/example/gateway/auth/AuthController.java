package com.example.gateway.auth;

import com.example.gateway.auth.AuthDtos.LoginRequest;
import com.example.gateway.auth.AuthDtos.MeResponse;
import com.example.gateway.auth.AuthDtos.RegisterRequest;
import com.example.gateway.auth.AuthDtos.TokenResponse;
import com.example.gateway.auth.AuthDtos.UserResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * The gateway's own endpoints; everything else is proxied. Local controllers are matched
 * before gateway routes, so {@code /auth/**} never reaches the shortener.
 */
@RestController
@RequestMapping("/auth")
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public Mono<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return auth.register(request.email(), request.password())
                .map(u -> new UserResponse(u.id(), u.email(), u.createdAt()));
    }

    @PostMapping("/login")
    public Mono<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return auth.login(request.email(), request.password());
    }

    /** Who does this token belong to? Read straight from the validated token; no database call. */
    @GetMapping("/me")
    public MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        return new MeResponse(jwt.getSubject(), jwt.getClaimAsString(TokenService.EMAIL_CLAIM),
                jwt.getIssuedAt(), jwt.getExpiresAt());
    }
}
