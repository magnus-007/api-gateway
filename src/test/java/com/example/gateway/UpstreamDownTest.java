package com.example.gateway;

import java.io.IOException;
import java.net.ServerSocket;

import com.example.gateway.auth.UserStore;
import com.example.gateway.ratelimit.RateLimiter;
import com.example.gateway.ratelimit.RateLimiter.Decision;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** When the shortener is down, clients get a 502 in the usual error format, not a stack trace. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.sql.init.mode=never",
        "gateway.jwt.secret=test-secret-that-is-at-least-32-bytes-long!"})
class UpstreamDownTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws IOException {
        int closedPort;
        try (ServerSocket s = new ServerSocket(0)) {
            closedPort = s.getLocalPort();   // free port with nothing listening once closed
        }
        registry.add("gateway.shortener-uri", () -> "http://127.0.0.1:" + closedPort);
    }

    @LocalServerPort int port;
    @MockitoBean UserStore users;
    @MockitoBean RateLimiter limiter;

    @Test
    void unreachableShortenerIs502() {
        when(limiter.tryConsume(anyString(), any())).thenReturn(Mono.just(new Decision(true, 1, 0)));

        WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build()
                .get().uri("/abc")
                .exchange()
                .expectStatus().isEqualTo(502)
                .expectBody().jsonPath("$.errorCode").isEqualTo("UPSTREAM_UNAVAILABLE");
    }
}
