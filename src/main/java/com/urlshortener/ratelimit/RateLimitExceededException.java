package com.urlshortener.ratelimit;

/** 429 Too Many Requests. */
public class RateLimitExceededException extends RuntimeException {

    private final transient RateLimitDecision decision;

    public RateLimitExceededException(RateLimitDecision decision) {
        super("Rate limit exceeded. Retry in " + decision.retryAfterSeconds() + " second(s).");
        this.decision = decision;
    }

    public RateLimitDecision decision() {
        return decision;
    }
}
