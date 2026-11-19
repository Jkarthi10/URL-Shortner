package com.urlshortener.ratelimit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applies the named token bucket (configured under {@code app.rate-limit.buckets.<name>}) to a
 * controller method, keyed per client IP.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimited {

    /** Bucket name in configuration. */
    String value();
}
