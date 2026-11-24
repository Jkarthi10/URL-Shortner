package com.urlshortener.url;

import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Removes a link from Redis after it changes (edited, deleted, disabled), using "delayed double delete".
 *
 * <p>Cache-aside has a race: request A reads the old row from PostgreSQL, we update the row and evict the
 * cache, then A writes its stale copy back into Redis, where it would be served for up to 24 hours.
 * For a link an admin just disabled for phishing, that's unacceptable. So the key is evicted now and once
 * more a moment later, after any in-flight read has finished writing.
 */
@Component
public class LinkCacheInvalidator {

    static final Duration SECOND_EVICTION_DELAY = Duration.ofSeconds(2);

    private final UrlCache cache;
    private final TaskScheduler scheduler;

    public LinkCacheInvalidator(UrlCache cache, TaskScheduler scheduler) {
        this.cache = cache;
        this.scheduler = scheduler;
    }

    public void invalidate(String shortCode) {
        cache.evict(shortCode);
        scheduler.schedule(() -> cache.evict(shortCode), Instant.now().plus(SECOND_EVICTION_DELAY));
    }
}
