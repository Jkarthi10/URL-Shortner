package com.urlshortener.ratelimit;

import java.time.Duration;

public record RateLimitDecision(boolean allowed, long limit, long remaining, Duration retryAfter) {

    /** Used when Redis is unreachable: we fail open rather than take the whole service down. */
    static RateLimitDecision failOpen(long limit) {
        return new RateLimitDecision(true, limit, limit, Duration.ZERO);
    }

    /** Retry-After header value: whole seconds, rounded up, at least 1. */
    public long retryAfterSeconds() {
        long millis = retryAfter.toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }
}
