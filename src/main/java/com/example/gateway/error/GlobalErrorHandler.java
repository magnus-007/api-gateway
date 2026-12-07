package com.example.gateway.error;

import java.net.ConnectException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

/**
 * The last stop for any exception in the gateway: controllers, routing, or the proxy call itself.
 * Order -2 puts it in front of Spring Boot's default handler (-1), which would otherwise answer
 * with a different JSON shape.
 *
 * <p>Errors returned by the shortener (its own 404, 409, 410...) are normal proxied responses,
 * not exceptions, so they pass through untouched. They already use the same format.
 */
@Component
@Order(-2)
public class GlobalErrorHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalErrorHandler.class);

    private final ProblemWriter problems;

    public GlobalErrorHandler(ProblemWriter problems) {
        this.problems = problems;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        // Our own errors (bad login, email taken...)
        if (ex instanceof ApiException api) {
            return problems.write(exchange, api.getStatus(), api.getErrorCode(), api.getMessage());
        }
        // @Valid failed on a request body: list every bad field
        if (ex instanceof WebExchangeBindException bind) {
            List<Map<String, String>> errors = bind.getFieldErrors().stream()
                    .map(fe -> Map.of("field", fe.getField(),
                            "message", fe.getDefaultMessage() == null ? "invalid" : fe.getDefaultMessage()))
                    .toList();
            return problems.write(exchange, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed", errors);
        }
        // Body missing or not JSON
        if (ex instanceof ServerWebInputException) {
            return problems.write(exchange, HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                    "Request body is missing or is not valid JSON");
        }
        // The shortener is down or unreachable
        if (hasCause(ex, ConnectException.class)) {
            log.warn("Upstream unavailable: {}", ex.getMessage());
            return problems.write(exchange, HttpStatus.BAD_GATEWAY, "UPSTREAM_UNAVAILABLE",
                    "The service behind the gateway is unavailable");
        }
        if (hasCause(ex, TimeoutException.class)) {
            return problems.write(exchange, HttpStatus.GATEWAY_TIMEOUT, "UPSTREAM_TIMEOUT",
                    "The service behind the gateway did not respond in time");
        }
        // Spring's own HTTP errors: unknown path, wrong method, gateway response timeout...
        if (ex instanceof ResponseStatusException rse) {
            HttpStatus status = HttpStatus.resolve(rse.getStatusCode().value());
            if (status == null) {
                status = HttpStatus.INTERNAL_SERVER_ERROR;
            }
            return problems.write(exchange, status, codeFor(status),
                    rse.getReason() != null ? rse.getReason() : status.getReasonPhrase());
        }
        log.error("Unhandled error on {}", exchange.getRequest().getPath(), ex);
        return problems.write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred");
    }

    private static String codeFor(HttpStatus status) {
        return switch (status) {
            case NOT_FOUND -> "NOT_FOUND";
            case METHOD_NOT_ALLOWED -> "METHOD_NOT_ALLOWED";
            case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
            case NOT_ACCEPTABLE -> "NOT_ACCEPTABLE";
            case GATEWAY_TIMEOUT -> "UPSTREAM_TIMEOUT";
            case SERVICE_UNAVAILABLE, BAD_GATEWAY -> "UPSTREAM_UNAVAILABLE";
            default -> status.is4xxClientError() ? "BAD_REQUEST" : "INTERNAL_ERROR";
        };
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
