package com.urlshortener.ratelimit;

import com.urlshortener.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TokenBucketRateLimiterTest {

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void failsOpenWhenRedisIsUnavailable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisScript<List> script = mock(RedisScript.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(redis, script);

        RateLimitDecision decision = limiter.tryConsume("create:1.2.3.4", new AppProperties.Bucket(10, 1));

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.limit()).isEqualTo(10);
    }

    @Test
    void retryAfterIsRoundedUpToWholeSeconds() {
        assertThat(new RateLimitDecision(false, 5, 0, java.time.Duration.ofMillis(1)).retryAfterSeconds()).isEqualTo(1);
        assertThat(new RateLimitDecision(false, 5, 0, java.time.Duration.ofMillis(1001)).retryAfterSeconds()).isEqualTo(2);
        assertThat(new RateLimitDecision(false, 5, 0, java.time.Duration.ofSeconds(5)).retryAfterSeconds()).isEqualTo(5);
    }
}
