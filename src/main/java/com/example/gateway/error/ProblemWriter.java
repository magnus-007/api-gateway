package com.example.gateway.error;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes an error response in the same RFC 9457 "problem detail" shape the URL shortener uses,
 * so a client sees one error format whether the error came from the gateway or the service behind it:
 *
 * <pre>
 * { "type": "about:blank", "title": "Too Many Requests", "status": 429,
 *   "detail": "...", "instance": "/auth/login",
 *   "errorCode": "RATE_LIMITED", "timestamp": "2026-12-07T10:15:30Z" }
 * </pre>
 *
 * Used by the error handler, the security entry points and the rate limiter, which all have to
 * write the response themselves because they run outside a controller.
 */
@Component
public class ProblemWriter {

    private final JsonMapper json;

    public ProblemWriter(JsonMapper json) {
        this.json = json;
    }

    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String errorCode, String detail) {
        return write(exchange, status, errorCode, detail, null);
    }

    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String errorCode, String detail,
                            List<Map<String, String>> fieldErrors) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.empty();   // too late to change anything; the client already has headers
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", status.getReasonPhrase());
        body.put("status", status.value());
        body.put("detail", detail);
        body.put("instance", exchange.getRequest().getPath().value());
        body.put("errorCode", errorCode);
        body.put("timestamp", Instant.now().toString());
        if (fieldErrors != null && !fieldErrors.isEmpty()) {
            body.put("errors", fieldErrors);
        }

        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(json.writeValueAsBytes(body));
        return response.writeWith(Mono.just(buffer));
    }
}
