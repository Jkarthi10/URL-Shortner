package com.urlshortener.ratelimit;

import com.urlshortener.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/** Distributed token bucket: state lives in Redis, so every app instance enforces the same limit. */
@Component
public class TokenBucketRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(TokenBucketRateLimiter.class);
    static final String KEY_PREFIX = "rate:";

    private final StringRedisTemplate redis;
    @SuppressWarnings("rawtypes")
    private final RedisScript<List> script;

    @SuppressWarnings("rawtypes")
    public TokenBucketRateLimiter(StringRedisTemplate redis, RedisScript<List> tokenBucketScript) {
        this.redis = redis;
        this.script = tokenBucketScript;
    }

    /**
     * @param key    identifies the bucket, e.g. {@code create:203.0.113.7}
     * @param bucket capacity and refill rate
     */
    public RateLimitDecision tryConsume(String key, AppProperties.Bucket bucket) {
        try {
            @SuppressWarnings("unchecked")
            List<Long> result = (List<Long>) redis.execute(
                    script,
                    List.of(KEY_PREFIX + key),
                    Long.toString(bucket.capacity()),
                    Double.toString(bucket.refillPerSecond()),
                    "1");
            if (result == null || result.size() != 3) {
                throw new IllegalStateException("Unexpected token bucket script result: " + result);
            }
            return new RateLimitDecision(
                    result.get(0) == 1L,
                    bucket.capacity(),
                    result.get(1),
                    Duration.ofMillis(result.get(2)));
        } catch (DataAccessException e) {
            log.warn("Rate limiter unavailable (Redis error), allowing request: {}", e.getMessage());
            return RateLimitDecision.failOpen(bucket.capacity());
        }
    }
}
