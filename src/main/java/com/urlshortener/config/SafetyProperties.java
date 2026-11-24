package com.urlshortener.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * @param googleApiKey   Google Safe Browsing API key; when blank, the external check is switched off
 *                       (the domain blocklist still applies)
 * @param googleApiUrl   base URL of the Safe Browsing API
 * @param blockedDomains destinations that are always refused (other URL shorteners, to stop redirect
 *                       chains that hide the real target). Subdomains are blocked too.
 * @param rescan         periodic re-check of existing links, because a safe URL can turn malicious later
 */
@Validated
@ConfigurationProperties(prefix = "app.safety")
public record SafetyProperties(
        String googleApiKey,
        @NotBlank String googleApiUrl,
        @NotNull List<String> blockedDomains,
        @Valid @NotNull Rescan rescan) {

    public boolean googleEnabled() {
        return googleApiKey != null && !googleApiKey.isBlank();
    }

    /**
     * @param cron         when the re-scan runs ("-" disables the schedule)
     * @param batchSize    links checked per run (Safe Browsing accepts up to 500 URLs per request)
     * @param recheckAfter a link is checked again once its last check is older than this
     */
    public record Rescan(boolean enabled, @NotBlank String cron, @Positive int batchSize, @NotNull Duration recheckAfter) {
    }
}
