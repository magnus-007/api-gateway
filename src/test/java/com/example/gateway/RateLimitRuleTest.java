package com.example.gateway;

import java.time.Duration;

import com.example.gateway.ratelimit.RateLimitRule;
import com.example.gateway.ratelimit.RateLimitRule.KeyType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimitRuleTest {

    @Test
    void refillRateIsTokensPerMillisecond() {
        RateLimitRule fivePerMinute = new RateLimitRule("login", "POST", "/auth/login", KeyType.IP, 5, 5, Duration.ofMinutes(1));
        assertThat(fivePerMinute.tokensPerMilli()).isEqualTo(5.0 / 60_000);
    }

    @Test
    void rejectsNonsenseRules() {
        assertThatThrownBy(() -> new RateLimitRule("x", null, "/x", KeyType.IP, 0, 1, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimitRule("x", null, "/x", KeyType.IP, 1, 1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimitRule("x", null, null, KeyType.IP, 1, 1, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
