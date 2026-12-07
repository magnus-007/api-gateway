package com.example.gateway.ratelimit;

import java.net.InetSocketAddress;
import java.util.List;

import com.example.gateway.config.GatewayProperties;
import com.example.gateway.error.ProblemWriter;
import com.example.gateway.ratelimit.RateLimitRule.KeyType;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

/**
 * Applies the rate limit rules from application.yml to every request.
 *
 * <p>Why a WebFilter and not Spring Cloud Gateway's built-in RequestRateLimiter filter: the
 * built-in one only runs on proxied routes, but the most important limit here is on
 * {@code /auth/login}, a local endpoint. A WebFilter sees every request, routed or local.
 *
 * <p>It runs after Spring Security (order 0 vs -100), so the token has already been checked
 * and USER rules can key on the user's id.
 *
 * <p>Response headers:
 * <ul>
 *   <li>{@code X-RateLimit-Limit}: bucket capacity</li>
 *   <li>{@code X-RateLimit-Remaining}: tokens left</li>
 *   <li>{@code Retry-After}: seconds to wait (only on 429)</li>
 * </ul>
 */
@Component
public class RateLimitFilter implements WebFilter, Ordered {

    private record CompiledRule(RateLimitRule rule, PathPattern pattern) {
        boolean matches(ServerWebExchange exchange) {
            return (rule.method() == null || rule.method().equalsIgnoreCase(exchange.getRequest().getMethod().name()))
                    && pattern.matches(PathContainer.parsePath(exchange.getRequest().getPath().value()));
        }
    }

    private final boolean enabled;
    private final List<CompiledRule> rules;
    private final RateLimiter limiter;
    private final ProblemWriter problems;

    public RateLimitFilter(GatewayProperties properties, RateLimiter limiter, ProblemWriter problems) {
        this.enabled = properties.rateLimit().enabled();
        this.rules = properties.rateLimit().rules().stream()
                .map(r -> new CompiledRule(r, PathPatternParser.defaultInstance.parse(r.path())))
                .toList();
        this.limiter = limiter;
        this.problems = problems;
    }

    @Override
    public int getOrder() {
        return 0;   // after Spring Security's filter chain (-100)
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!enabled) {
            return chain.filter(exchange);
        }
        RateLimitRule rule = rules.stream().filter(r -> r.matches(exchange)).map(CompiledRule::rule).findFirst().orElse(null);
        if (rule == null) {
            return chain.filter(exchange);   // no rule for this path
        }
        return subjectOf(exchange, rule.key())
                .flatMap(subject -> limiter.tryConsume("rl:" + rule.name() + ":" + subject, rule))
                .flatMap(decision -> {
                    var headers = exchange.getResponse().getHeaders();
                    headers.set("X-RateLimit-Limit", Integer.toString(rule.capacity()));
                    if (decision.remaining() >= 0) {
                        headers.set("X-RateLimit-Remaining", Long.toString(decision.remaining()));
                    }
                    if (decision.allowed()) {
                        return chain.filter(exchange);
                    }
                    long retrySeconds = Math.max(1, (decision.retryAfterMillis() + 999) / 1000);
                    headers.set("Retry-After", Long.toString(retrySeconds));
                    return problems.write(exchange, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                            "Too many requests; try again in " + retrySeconds + " s");
                });
    }

    /** "user:&lt;id&gt;" for a USER rule with a valid token, otherwise "ip:&lt;address&gt;". */
    private static Mono<String> subjectOf(ServerWebExchange exchange, KeyType key) {
        Mono<String> ip = Mono.fromSupplier(() -> "ip:" + clientIp(exchange));
        if (key == KeyType.IP) {
            return ip;
        }
        return exchange.getPrincipal()
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(p -> "user:" + p.getName())
                .switchIfEmpty(ip);
    }

    /**
     * The TCP peer address. Behind a load balancer this would be the balancer's address; then set
     * {@code server.forward-headers-strategy=native} so Spring uses X-Forwarded-For, and only if
     * the balancer overwrites that header (otherwise clients could fake their IP).
     */
    private static String clientIp(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (remote == null) {
            return "unknown";
        }
        return remote.getAddress() != null ? remote.getAddress().getHostAddress() : remote.getHostString();
    }
}
