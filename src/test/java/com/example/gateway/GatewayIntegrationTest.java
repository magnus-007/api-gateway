package com.example.gateway;

import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End to end with real Postgres (users) and real Redis (rate limit buckets) in containers; the
 * shortener is still faked. Skipped, not failed, when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "gateway.jwt.secret=test-secret-that-is-at-least-32-bytes-long!")
class GatewayIntegrationTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static final FakeShortener shortener = new FakeShortener();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://" + postgres.getHost() + ":"
                + postgres.getFirstMappedPort() + "/" + postgres.getDatabaseName());
        registry.add("spring.r2dbc.username", postgres::getUsername);
        registry.add("spring.r2dbc.password", postgres::getPassword);
        registry.add("gateway.shortener-uri", shortener::uri);
    }

    @AfterAll
    static void stop() {
        shortener.close();
    }

    @LocalServerPort int port;

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void registerLoginAndCallTheApi() {
        client().post().uri("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "carol@example.com", "password", "password123"))
                .exchange().expectStatus().isCreated();
        client().post().uri("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "CAROL@example.com", "password", "password123"))
                .exchange().expectStatus().isEqualTo(409);

        Map<?, ?> login = client().post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "carol@example.com", "password", "password123"))
                .exchange().expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody();
        String token = (String) login.get("accessToken");

        client().get().uri("/api/urls/abc").header("Authorization", "Bearer " + token)
                .exchange().expectStatus().isOk();
        assertThat(shortener.lastRequest().header("X-User-Email")).isEqualTo("carol@example.com");
    }

    @Test
    void sixthLoginAttemptWithinAMinuteIsRateLimited() {
        for (int i = 1; i <= 5; i++) {
            client().post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("email", "nobody@example.com", "password", "wrong-password"))
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectHeader().valueEquals("X-RateLimit-Remaining", String.valueOf(5 - i));
        }
        client().post().uri("/auth/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "nobody@example.com", "password", "wrong-password"))
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().exists("Retry-After")
                .expectBody().jsonPath("$.errorCode").isEqualTo("RATE_LIMITED");
    }
}
