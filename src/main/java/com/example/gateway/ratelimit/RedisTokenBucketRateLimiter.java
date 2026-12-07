package com.example.gateway.ratelimit;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * A token bucket stored in Redis, so every gateway instance shares the same limits.
 *
 * <p>The whole check-and-take runs inside Redis as one Lua script ({@code scripts/token_bucket.lua}).
 * Redis runs a script atomically, so two concurrent requests can never both take the last
 * token. Doing "read tokens, then write tokens" from Java would be a race.
 *
 * <p>If Redis is unreachable the request is <b>allowed</b> (fail open): a Redis outage
 * should not take the whole API down. The opposite choice (fail closed) is safer for
 * login brute-force protection; it's a one-line change below.
 */
@Component
public class RedisTokenBucketRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisTokenBucketRateLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SCRIPT =
            RedisScript.of(new ClassPathResource("scripts/token_bucket.lua"), List.class);

    private final ReactiveStringRedisTemplate redis;

    public RedisTokenBucketRateLimiter(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Mono<Decision> tryConsume(String bucketKey, RateLimitRule rule) {
        List<String> args = List.of(
                Integer.toString(rule.capacity()),
                Double.toString(rule.tokensPerMilli()),
                "1");
        return redis.execute(SCRIPT, List.of(bucketKey), args)
                .next()
                .map(RedisTokenBucketRateLimiter::toDecision)
                .onErrorResume(e -> {
                    log.warn("Rate limiter unavailable, allowing request ({}): {}", bucketKey, e.getMessage());
                    return Mono.just(new Decision(true, -1, 0));   // fail open
                });
    }

    @SuppressWarnings("rawtypes")
    private static Decision toDecision(List result) {
        // The script returns {allowed (1/0), remaining tokens, retry-after ms}
        return new Decision(
                ((Number) result.get(0)).longValue() == 1,
                ((Number) result.get(1)).longValue(),
                ((Number) result.get(2)).longValue());
    }
}
