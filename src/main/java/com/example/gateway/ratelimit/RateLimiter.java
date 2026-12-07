package com.example.gateway.ratelimit;

import reactor.core.publisher.Mono;

/** Takes one token from a bucket. An interface so tests can swap in a fake instead of Redis. */
public interface RateLimiter {

    /**
     * @param bucketKey which bucket, e.g. {@code rl:login:ip:203.0.113.7}
     * @param rule      the bucket's size and refill speed
     */
    Mono<Decision> tryConsume(String bucketKey, RateLimitRule rule);

    /**
     * @param allowed          whether the request may go ahead
     * @param remaining        tokens left after this request
     * @param retryAfterMillis when denied: how long until a token is available
     */
    record Decision(boolean allowed, long remaining, long retryAfterMillis) {
    }
}
