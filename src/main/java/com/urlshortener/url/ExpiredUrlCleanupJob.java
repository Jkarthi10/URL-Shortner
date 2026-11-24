package com.urlshortener.url;

import com.urlshortener.config.AppProperties;
import com.urlshortener.lock.DistributedLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Expiry is enforced lazily on every read (410 Gone). This job purges rows that have been expired for
 * longer than the grace period so the table doesn't grow forever.
 *
 * <ul>
 *   <li>Runs on one instance at a time, using a Redis lock.</li>
 *   <li>Deletes in small batches, each in its own transaction, so a large backlog doesn't hold locks or
 *       bloat the write-ahead log the way a single huge DELETE would.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "app.cleanup", name = "enabled", havingValue = "true")
class ExpiredUrlCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ExpiredUrlCleanupJob.class);
    static final String LOCK_NAME = "expired-url-cleanup";
    private static final Duration LOCK_TTL = Duration.ofMinutes(30);

    private final ShortUrlRepository repository;
    private final DistributedLock lock;
    private final AppProperties.Cleanup config;
    private final Clock clock;

    ExpiredUrlCleanupJob(ShortUrlRepository repository, DistributedLock lock, AppProperties properties, Clock clock) {
        this.repository = repository;
        this.lock = lock;
        this.config = properties.cleanup();
        this.clock = clock;
    }

    @Scheduled(cron = "${app.cleanup.cron}")
    void scheduledPurge() {
        lock.runExclusively(LOCK_NAME, LOCK_TTL, this::purgeExpired);
    }

    /** @return number of rows deleted */
    int purgeExpired() {
        Instant cutoff = clock.instant().minus(config.gracePeriod());
        int total = 0;
        int deleted;
        do {
            deleted = repository.deleteExpiredBatch(cutoff, config.batchSize());
            total += deleted;
        } while (deleted == config.batchSize());

        if (total > 0) {
            log.info("Purged {} short URLs that expired before {}", total, cutoff);
        }
        return total;
    }
}
