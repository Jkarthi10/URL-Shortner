package com.urlshortener.url;

import com.urlshortener.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * Expiry is enforced lazily on every read (410 Gone). This job purges rows that have been expired
 * for longer than the grace period so the table doesn't grow forever.
 *
 * <p>Safe to run on several instances at once because the DELETE is idempotent.
 */
@Component
@ConditionalOnProperty(prefix = "app.cleanup", name = "enabled", havingValue = "true")
class ExpiredUrlCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ExpiredUrlCleanupJob.class);

    private final ShortUrlRepository repository;
    private final AppProperties.Cleanup config;
    private final Clock clock;

    ExpiredUrlCleanupJob(ShortUrlRepository repository, AppProperties properties, Clock clock) {
        this.repository = repository;
        this.config = properties.cleanup();
        this.clock = clock;
    }

    @Scheduled(cron = "${app.cleanup.cron}")
    void purgeExpired() {
        Instant cutoff = clock.instant().minus(config.gracePeriod());
        int deleted = repository.deleteExpiredBefore(cutoff);
        if (deleted > 0) {
            log.info("Purged {} short URLs that expired before {}", deleted, cutoff);
        }
    }
}
