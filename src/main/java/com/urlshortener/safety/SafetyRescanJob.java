package com.urlshortener.safety;

import com.urlshortener.config.SafetyProperties;
import com.urlshortener.lock.DistributedLock;
import com.urlshortener.moderation.ModerationService;
import com.urlshortener.url.ShortUrl;
import com.urlshortener.url.ShortUrlRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A URL that was safe when shortened can be turned malicious later, by a compromised site or a domain
 * that changed hands. This job re-checks active links, least recently checked first, and disables any
 * that are now flagged. Links that couldn't be checked at creation time (provider down) are first in line.
 */
@Component
@ConditionalOnProperty(prefix = "app.safety.rescan", name = "enabled", havingValue = "true")
public class SafetyRescanJob {

    private static final Logger log = LoggerFactory.getLogger(SafetyRescanJob.class);
    static final String LOCK_NAME = "safety-rescan";
    private static final Duration LOCK_TTL = Duration.ofMinutes(15);

    private final ShortUrlRepository urls;
    private final UrlSafetyChecker checker;
    private final ModerationService moderation;
    private final DistributedLock lock;
    private final SafetyProperties.Rescan config;
    private final Clock clock;

    public SafetyRescanJob(ShortUrlRepository urls, UrlSafetyChecker checker, ModerationService moderation,
                           DistributedLock lock, SafetyProperties properties, Clock clock) {
        this.urls = urls;
        this.checker = checker;
        this.moderation = moderation;
        this.lock = lock;
        this.config = properties.rescan();
        this.clock = clock;
    }

    public record Result(int checked, int disabled) {
    }

    @Scheduled(cron = "${app.safety.rescan.cron}")
    void scheduledRescan() {
        if (checker.enabled()) {
            lock.runExclusively(LOCK_NAME, LOCK_TTL, this::rescanBatch);
        }
    }

    public Result rescanBatch() {
        if (!checker.enabled()) {
            return new Result(0, 0);
        }
        Instant now = clock.instant();
        List<ShortUrl> due = urls.findDueForSafetyCheck(now, now.minus(config.recheckAfter()), config.batchSize());
        if (due.isEmpty()) {
            return new Result(0, 0);
        }

        Map<String, String> threats;
        try {
            threats = checker.findThreats(due.stream().map(ShortUrl::getLongUrl).toList());
        } catch (SafetyCheckUnavailableException e) {
            log.warn("Safety re-scan skipped: {}", e.getMessage());
            return new Result(0, 0);
        }

        int disabled = 0;
        for (ShortUrl url : due) {
            String threat = threats.get(url.getLongUrl());
            if (threat != null) {
                moderation.disable(url.getShortCode(),
                        "Flagged by Google Safe Browsing as " + UrlSafetyService.describe(threat));
                disabled++;
            }
        }
        urls.markSafetyChecked(due.stream().map(ShortUrl::getId).toList(), now);

        if (disabled > 0) {
            log.warn("Safety re-scan disabled {} of {} links", disabled, due.size());
        }
        return new Result(due.size(), disabled);
    }
}
