package com.urlshortener.ratelimit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applies a token bucket (configured under {@code app.rate-limit.buckets.<name>}) to a controller method.
 *
 * <ul>
 *   <li>Anonymous callers: bucket {@link #value()}, keyed per client IP.</li>
 *   <li>Signed-in callers (session or API key): bucket {@link #authenticated()} keyed per account, if set.
 *       Accounts are accountable, so they usually get a bigger allowance, and they can't dodge the limit
 *       by switching IPs.</li>
 * </ul>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimited {

    /** Bucket for anonymous callers, keyed by IP. */
    String value();

    /** Bucket for signed-in callers, keyed by account. Empty = use {@link #value()} by IP for everyone. */
    String authenticated() default "";
}
