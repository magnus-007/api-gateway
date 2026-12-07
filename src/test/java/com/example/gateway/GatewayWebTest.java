package com.example.gateway;

import java.time.Instant;
import java.util.UUID;

import com.example.gateway.auth.TokenService;
import com.example.gateway.auth.User;
import com.example.gateway.auth.UserStore;
import com.example.gateway.ratelimit.RateLimiter;
import com.example.gateway.ratelimit.RateLimiter.Decision;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * The whole gateway running on a real port, with the database and Redis replaced by mocks and
 * the shortener replaced by {@link FakeShortener}. Runs without Docker.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.sql.init.mode=never",
        "gateway.jwt.secret=test-secret-that-is-at-least-32-bytes-long!"})
class GatewayWebTest {

    static final FakeShortener shortener = new FakeShortener();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("gateway.shortener-uri", shortener::uri);
    }

    @AfterAll
    static void stop() {
        shortener.close();
    }

    @LocalServerPort int port;
    @Autowired TokenService tokens;
    @Autowired PasswordEncoder passwords;
    @MockitoBean UserStore users;
    @MockitoBean RateLimiter limiter;

    WebTestClient client;
    final User alice = new User(UUID.randomUUID(), "alice@example.com", null, Instant.now());

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        shortener.reset();
        when(limiter.tryConsume(anyString(), any())).thenReturn(Mono.just(new Decision(true, 4, 0)));
    }

    private String tokenFor(User user) {
        return tokens.issue(user).accessToken();
    }

    // ---- auth endpoints ----

    @Test
    void registerCreatesUser() {
        when(users.existsByEmail("bob@example.com")).thenReturn(Mono.just(false));
        when(users.insert(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        client.post().uri("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"email\":\"Bob@Example.com\",\"password\":\"password123\"}")
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.email").isEqualTo("bob@example.com")   // lowercased
                .jsonPath("$.id").exists()
                .jsonPath("$.passwordHash").doesNotExist();
    }

    @Test
    void registerValidatesInput() {
        client.post().uri("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"email\":\"not-an-email\",\"password\":\"short\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.errorCode").isEqualTo("VALIDATION_FAILED")
                .jsonPath("$.errors.length()").isEqualTo(2)
                .jsonPath("$.instance").isEqualTo("/auth/register");
    }

    @Test
    void registerWithTakenEmailIsConflict() {
        when(users.existsByEmail("alice@example.com")).thenReturn(Mono.just(true));

        client.post().uri("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"email\":\"alice@example.com\",\"password\":\"password123\"}")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.errorCode").isEqualTo("EMAIL_TAKEN");
    }

    @Test
    void malformedJsonIsRejected() {
        client.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON).bodyValue("{oops")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errorCode").isEqualTo("MALFORMED_REQUEST");
    }

    @Test
    void loginReturnsTokenThatWorksOnMe() {
        User stored = new User(alice.id(), alice.email(), passwords.encode("password123"), Instant.now());
        when(users.findByEmail("alice@example.com")).thenReturn(Mono.just(stored));

        java.util.Map<?, ?> body = client.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"email\":\"alice@example.com\",\"password\":\"password123\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody(java.util.Map.class).returnResult().getResponseBody();
        assertThat(body.get("tokenType")).isEqualTo("Bearer");
        assertThat(body.get("expiresIn")).isEqualTo(3600);
        String token = (String) body.get("accessToken");

        client.get().uri("/auth/me").header("Authorization", "Bearer " + token)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(alice.id().toString())
                .jsonPath("$.email").isEqualTo("alice@example.com");
    }

    @Test
    void wrongPasswordAndUnknownEmailGiveTheSameAnswer() {
        User stored = new User(alice.id(), alice.email(), passwords.encode("password123"), Instant.now());
        when(users.findByEmail("alice@example.com")).thenReturn(Mono.just(stored));
        when(users.findByEmail("nobody@example.com")).thenReturn(Mono.empty());

        for (String body : new String[] {
                "{\"email\":\"alice@example.com\",\"password\":\"wrong-password\"}",
                "{\"email\":\"nobody@example.com\",\"password\":\"password123\"}"}) {
            client.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody()
                    .jsonPath("$.errorCode").isEqualTo("INVALID_CREDENTIALS")
                    .jsonPath("$.detail").isEqualTo("Email or password is incorrect");
        }
    }

    // ---- security rules ----

    @Test
    void apiWithoutTokenIs401() {
        client.post().uri("/api/urls").contentType(MediaType.APPLICATION_JSON).bodyValue("{\"url\":\"https://x.com\"}")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.errorCode").isEqualTo("UNAUTHORIZED");
        assertThat(shortener.lastRequest()).isNull();   // never reached the shortener
    }

    @Test
    void apiWithGarbageTokenIs401() {
        client.get().uri("/api/urls/abc").header("Authorization", "Bearer not.a.jwt")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.errorCode").isEqualTo("UNAUTHORIZED");
    }

    @Test
    void unknownPathsAreDeniedOrNotFound() {
        client.get().uri("/admin/secret").exchange().expectStatus().isUnauthorized();   // default deny
        client.get().uri("/favicon.ico").exchange()                                      // public, but no route
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.errorCode").isEqualTo("NOT_FOUND");
    }

    // ---- proxying ----

    @Test
    void apiCallIsForwardedWithUserHeadersAndWithoutToken() {
        client.post().uri("/api/urls").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + tokenFor(alice))
                .header("X-User-Id", "someone-else")          // spoof attempt
                .header("X-User-Role", "admin")               // spoof attempt
                .bodyValue("{\"url\":\"https://example.com\"}")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-RateLimit-Limit", "20")
                .expectHeader().valueEquals("X-RateLimit-Remaining", "4")
                .expectBody().jsonPath("$.path").isEqualTo("/api/urls");

        FakeShortener.Received got = shortener.lastRequest();
        assertThat(got.method()).isEqualTo("POST");
        assertThat(got.header("X-User-Id")).isEqualTo(alice.id().toString());
        assertThat(got.header("X-User-Email")).isEqualTo("alice@example.com");
        assertThat(got.header("X-User-Role")).isNull();
        assertThat(got.header("Authorization")).isNull();
    }

    @Test
    void redirectIsPublicAndPassedThrough() {
        client.get().uri("/abc").header("X-User-Id", "spoofed")
                .exchange()
                .expectStatus().isFound()
                .expectHeader().valueEquals("Location", "https://example.com/target");

        assertThat(shortener.lastRequest().path()).isEqualTo("/abc");
        assertThat(shortener.lastRequest().header("X-User-Id")).isNull();
    }

    // ---- rate limiting ----

    @Test
    void deniedByRateLimiterIs429WithRetryAfter() {
        when(limiter.tryConsume(eq("rl:login:ip:127.0.0.1"), any())).thenReturn(Mono.just(new Decision(false, 0, 11_200)));

        client.post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"email\":\"a@b.com\",\"password\":\"x\"}")
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().valueEquals("Retry-After", "12")
                .expectHeader().valueEquals("X-RateLimit-Limit", "5")
                .expectHeader().valueEquals("X-RateLimit-Remaining", "0")
                .expectBody()
                .jsonPath("$.errorCode").isEqualTo("RATE_LIMITED")
                .jsonPath("$.status").isEqualTo(429);
    }

    @Test
    void userRulesAreKeyedByUserIdNotIp() {
        when(limiter.tryConsume(eq("rl:api:user:" + alice.id()), any())).thenReturn(Mono.just(new Decision(false, 0, 1000)));

        client.get().uri("/api/urls/abc/stats").header("Authorization", "Bearer " + tokenFor(alice))
                .exchange()
                .expectStatus().isEqualTo(429);
        assertThat(shortener.lastRequest()).isNull();
    }
}
