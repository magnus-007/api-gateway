package com.example.gateway;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.example.gateway.auth.TokenService;
import com.example.gateway.auth.User;
import com.example.gateway.config.GatewayProperties;
import com.example.gateway.security.JwtConfigAccess;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenServiceTest {

    private static final String SECRET = "test-secret-that-is-at-least-32-bytes-long!";
    private static final User USER = new User(UUID.randomUUID(), "a@example.com", "hash", Instant.now());

    private static GatewayProperties props(String secret, String issuer) {
        return new GatewayProperties(null, new GatewayProperties.Jwt(secret, issuer, Duration.ofHours(1)),
                new GatewayProperties.RateLimit(true, List.of()));
    }

    private static String tokenAt(Instant when, String secret, String issuer) {
        JwtConfigAccess jwt = new JwtConfigAccess(props(secret, issuer));
        return new TokenService(jwt.encoder(), props(secret, issuer), Clock.fixed(when, ZoneOffset.UTC))
                .issue(USER).accessToken();
    }

    private static Jwt decode(String token) {
        return new JwtConfigAccess(props(SECRET, "url-shortener-gateway")).decoder().decode(token).block();
    }

    @Test
    void issuedTokenRoundTrips() {
        Jwt jwt = decode(tokenAt(Instant.now(), SECRET, "url-shortener-gateway"));

        assertThat(jwt.getSubject()).isEqualTo(USER.id().toString());
        assertThat(jwt.getClaimAsString("email")).isEqualTo("a@example.com");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void expiredTokenIsRejected() {
        String token = tokenAt(Instant.now().minus(Duration.ofHours(2)), SECRET, "url-shortener-gateway");
        assertThatThrownBy(() -> decode(token)).isInstanceOf(JwtException.class).hasMessageContaining("expired");
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        String token = tokenAt(Instant.now(), "a-completely-different-secret-of-32-bytes!!", "url-shortener-gateway");
        assertThatThrownBy(() -> decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() {
        String token = tokenAt(Instant.now(), SECRET, "someone-else");
        assertThatThrownBy(() -> decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tamperedTokenIsRejected() {
        String token = tokenAt(Instant.now(), SECRET, "url-shortener-gateway");
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1].substring(0, parts[1].length() - 2) + "AA." + parts[2];
        assertThatThrownBy(() -> decode(tampered)).isInstanceOf(JwtException.class);
    }

    @Test
    void shortSecretFailsAtStartup() {
        assertThatThrownBy(() -> new JwtConfigAccess(props("too-short", "x"))).isInstanceOf(IllegalStateException.class);
    }
}
