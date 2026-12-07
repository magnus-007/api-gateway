package com.example.gateway.routing;

import java.util.List;

import com.example.gateway.auth.TokenService;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Tells the shortener who is calling, on every proxied request.
 *
 * <ol>
 *   <li>Removes any {@code X-User-*} headers the client sent. Otherwise anyone could claim to be
 *       any user by sending {@code X-User-Id} themselves.</li>
 *   <li>Adds {@code X-User-Id} and {@code X-User-Email} from the validated token.</li>
 *   <li>Removes {@code Authorization}: the token has been checked here and the shortener does
 *       not need it, so it travels no further than it must.</li>
 * </ol>
 *
 * The shortener can trust these headers only because it is not reachable except through the
 * gateway (in docker-compose it publishes no port).
 */
@Component
public class UserHeadersFilter implements GlobalFilter, Ordered {

    public static final String USER_ID = "X-User-Id";
    public static final String USER_EMAIL = "X-User-Email";

    @Override
    public int getOrder() {
        return 0;   // before the filter that sends the request to the shortener
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return exchange.getPrincipal()
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(p -> ((JwtAuthenticationToken) p).getToken())
                .map(jwt -> withHeaders(exchange, jwt))
                .defaultIfEmpty(withHeaders(exchange, null))
                .flatMap(chain::filter);
    }

    private static ServerWebExchange withHeaders(ServerWebExchange exchange, Jwt jwt) {
        ServerHttpRequest request = exchange.getRequest().mutate().headers(h -> {
            List<String> spoofed = h.headerNames().stream()
                    .filter(name -> name.regionMatches(true, 0, "X-User-", 0, 7))
                    .toList();
            spoofed.forEach(h::remove);
            h.remove(HttpHeaders.AUTHORIZATION);
            if (jwt != null) {
                h.set(USER_ID, jwt.getSubject());
                String email = jwt.getClaimAsString(TokenService.EMAIL_CLAIM);
                if (email != null) {
                    h.set(USER_EMAIL, email);
                }
            }
        }).build();
        return exchange.mutate().request(request).build();
    }
}
