package com.example.gateway;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;

/**
 * A stand-in for the URL shortener, built on the JDK's tiny HTTP server, so gateway tests can
 * check exactly what the gateway forwards without running the real service.
 *
 * <ul>
 *   <li>{@code GET /abc} answers 302 to https://example.com/target (like a redirect)</li>
 *   <li>anything else answers 200 with {@code {"path": "..."}}</li>
 * </ul>
 * The last request's method, path and headers are kept for assertions.
 */
public final class FakeShortener implements AutoCloseable {

    public record Received(String method, String path, Map<String, List<String>> headers) {
        public String header(String name) {
            return headers.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(name))
                    .map(e -> e.getValue().get(0))
                    .findFirst().orElse(null);
        }
    }

    private final HttpServer server;
    private final AtomicReference<Received> last = new AtomicReference<>();

    public FakeShortener() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", exchange -> {
            Headers copy = new Headers();
            copy.putAll(exchange.getRequestHeaders());
            last.set(new Received(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), copy));
            exchange.getRequestBody().readAllBytes();
            if (exchange.getRequestURI().getPath().equals("/abc")) {
                exchange.getResponseHeaders().add("Location", "https://example.com/target");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            byte[] body = ("{\"path\":\"" + exchange.getRequestURI().getPath() + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    public String uri() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public Received lastRequest() {
        return last.get();
    }

    public void reset() {
        last.set(null);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
