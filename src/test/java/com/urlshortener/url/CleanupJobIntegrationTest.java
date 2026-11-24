package com.urlshortener.url;

import com.urlshortener.AbstractIntegrationTest;
import com.urlshortener.id.SnowflakeIdGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Batch purge of long-expired links, run by one instance at a time. Test batch size is 10. */
class CleanupJobIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private ExpiredUrlCleanupJob job;

    @Autowired
    private SnowflakeIdGenerator ids;

    private void insert(int count, Instant expiresAt) {
        for (int i = 0; i < count; i++) {
            long id = ids.nextId();
            repository.save(new ShortUrl(id, "c" + id, "https://example.com", false, RedirectType.TEMPORARY,
                    Instant.now().minus(Duration.ofDays(400)), expiresAt));
        }
    }

    @Test
    void deletesLongExpiredLinksInBatches() {
        Instant now = Instant.now();
        insert(25, now.minus(Duration.ofDays(31)));   // past the 30-day grace period
        insert(3, now.minus(Duration.ofDays(1)));     // expired, but still answering 410
        insert(2, null);                              // never expire

        int deleted = job.purgeExpired();

        assertThat(deleted).isEqualTo(25);            // three batches: 10 + 10 + 5
        assertThat(repository.count()).isEqualTo(5);
    }

    @Test
    void skipsWhenAnotherInstanceHoldsTheLock() {
        insert(4, Instant.now().minus(Duration.ofDays(31)));
        redis.opsForValue().set("lock:" + ExpiredUrlCleanupJob.LOCK_NAME, "another-instance", Duration.ofMinutes(5));

        job.scheduledPurge();

        assertThat(repository.count()).isEqualTo(4);

        redis.delete("lock:" + ExpiredUrlCleanupJob.LOCK_NAME);
        job.scheduledPurge();
        assertThat(repository.count()).isZero();
    }
}
