package com.example.gateway.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import com.example.gateway.ratelimit.RateLimitRule;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Everything configurable about the gateway, bound from {@code gateway.*} in application.yml.
 *
 * @param shortenerUri where the URL shortener service lives, e.g. {@code http://shortener:8080}
 * @param jwt          token signing settings
 * @param rateLimit    rate limit rules
 */
@ConfigurationProperties("gateway")
public record GatewayProperties(
        URI shortenerUri,
        Jwt jwt,
        @DefaultValue RateLimit rateLimit) {

    /**
     * @param secret HMAC key used to sign and verify tokens; at least 32 bytes (256 bits) for HS256
     * @param issuer value of the {@code iss} claim; tokens from any other issuer are rejected
     * @param ttl    how long an access token is valid
     */
    public record Jwt(
            String secret,
            @DefaultValue("url-shortener-gateway") String issuer,
            @DefaultValue("1h") Duration ttl) {
    }

    /**
     * @param enabled turn rate limiting off entirely (handy for load tests)
     * @param rules   checked top to bottom; the first rule matching a request applies, others are ignored
     */
    public record RateLimit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue List<RateLimitRule> rules) {
    }
}
