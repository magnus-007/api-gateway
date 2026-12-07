package com.example.gateway.routing;

import com.example.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

/**
 * Which requests are forwarded to the URL shortener. Paths are passed through unchanged:
 * {@code GET gateway/api/urls/abc} becomes {@code GET shortener/api/urls/abc}.
 *
 * <p>Only these paths reach the shortener. Anything else gets a 404 (or 401) from the gateway.
 * Access rules for each path are in {@code SecurityConfig}; limits are in application.yml.
 */
@Configuration
public class RouteConfig {

    @Bean
    RouteLocator routes(RouteLocatorBuilder builder, GatewayProperties properties) {
        String shortener = properties.shortenerUri().toString();
        return builder.routes()
                // The REST API: create, read, stats, delete. Requires a token (SecurityConfig).
                .route("shortener-api", r -> r.path("/api/**").uri(shortener))
                // The public redirect. Same code pattern the shortener accepts, so /favicon.ico etc. don't match.
                .route("shortener-redirect", r -> r.method(HttpMethod.GET).and()
                        .path("/{code:[A-Za-z0-9_-]{1,32}}").uri(shortener))
                // The shortener's Swagger UI and OpenAPI document.
                .route("shortener-docs", r -> r.method(HttpMethod.GET).and()
                        .path("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").uri(shortener))
                .build();
    }
}
