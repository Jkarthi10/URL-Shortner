package com.urlshortener.moderation;

import com.urlshortener.common.ApiException;
import com.urlshortener.url.LinkCacheInvalidator;
import com.urlshortener.url.ShortUrl;
import com.urlshortener.url.ShortUrlNotFoundException;
import com.urlshortener.url.ShortUrlRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

/** The admin "kill switch": disabling a link stops it redirecting everywhere, immediately. */
@Service
public class ModerationService {

    private static final Logger log = LoggerFactory.getLogger(ModerationService.class);
    static final String DEFAULT_REASON = "Disabled by an administrator";
    private static final int MAX_REASON_LENGTH = 255;

    private final ShortUrlRepository urls;
    private final LinkReportRepository reports;
    private final LinkCacheInvalidator invalidator;
    private final Clock clock;

    public ModerationService(ShortUrlRepository urls, LinkReportRepository reports, LinkCacheInvalidator invalidator,
                             Clock clock) {
        this.urls = urls;
        this.reports = reports;
        this.invalidator = invalidator;
        this.clock = clock;
    }

    /** Disables the link, evicts it from every cache, and closes its open reports. */
    public ShortUrl disable(String shortCode, String reason) {
        ShortUrl url = urls.findByShortCode(shortCode).orElseThrow(() -> new ShortUrlNotFoundException(shortCode));
        String cleanReason = reason == null || reason.isBlank() ? DEFAULT_REASON : reason.trim();
        if (cleanReason.length() > MAX_REASON_LENGTH) {
            throw ApiException.badRequest("Keep the reason under " + MAX_REASON_LENGTH + " characters.");
        }
        Instant now = clock.instant();
        url.disable(cleanReason, now);
        ShortUrl saved = urls.save(url);
        invalidator.invalidate(shortCode);
        reports.resolveOpenReports(shortCode, now, ReportStatus.OPEN, ReportStatus.RESOLVED);
        log.info("Short URL {} disabled: {}", shortCode, cleanReason);
        return saved;
    }

    public ShortUrl enable(String shortCode) {
        ShortUrl url = urls.findByShortCode(shortCode).orElseThrow(() -> new ShortUrlNotFoundException(shortCode));
        url.enable();
        ShortUrl saved = urls.save(url);
        invalidator.invalidate(shortCode);
        log.info("Short URL {} re-enabled", shortCode);
        return saved;
    }
}
