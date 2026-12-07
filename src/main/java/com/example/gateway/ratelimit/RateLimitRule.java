package com.example.gateway.ratelimit;

import java.time.Duration;

/**
 * One rate limit, as written in application.yml:
 *
 * <pre>
 * - name: login            # used in the Redis key and in logs
 *   method: POST           # optional; omit to match every method
 *   path: /auth/login      # Spring path pattern: /api/** or /* work
 *   key: IP                # whose bucket: IP (client address) or USER (token subject, IP if anonymous)
 *   capacity: 5            # bucket size = the largest burst allowed
 *   refill-tokens: 5       # this many tokens are added back...
 *   refill-period: 1m      # ...spread evenly over this period
 * </pre>
 *
 * So the rule above allows a burst of 5 logins, then 1 more every 12 seconds (5 per minute).
 */
public record RateLimitRule(
        String name,
        String method,
        String path,
        KeyType key,
        int capacity,
        int refillTokens,
        Duration refillPeriod) {

    public enum KeyType { IP, USER }

    public RateLimitRule {
        if (name == null || path == null || key == null || refillPeriod == null) {
            throw new IllegalArgumentException("rate limit rule needs name, path, key and refill-period");
        }
        if (capacity < 1 || refillTokens < 1 || refillPeriod.isZero() || refillPeriod.isNegative()) {
            throw new IllegalArgumentException("rate limit rule '" + name + "': capacity, refill-tokens and refill-period must be positive");
        }
    }

    /** Refill speed in tokens per millisecond, the unit the Lua script works in. */
    public double tokensPerMilli() {
        return (double) refillTokens / refillPeriod.toMillis();
    }
}
