package com.urlshortener.safety;

import com.urlshortener.config.SafetyProperties;
import com.urlshortener.url.InvalidUrlRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs before a destination is saved (on create and on edit):
 * <ol>
 *   <li>Blocklist: other URL shorteners are refused, because chaining shorteners is a common way to
 *       hide a malicious destination from checks like this one.</li>
 *   <li>Google Safe Browsing, if configured.</li>
 * </ol>
 * If Safe Browsing is unreachable the link is still accepted (fail open, like the cache and rate
 * limiter) but left unchecked, so the hourly re-scan job checks it as soon as possible.
 */
@Service
public class UrlSafetyService {

    private static final Logger log = LoggerFactory.getLogger(UrlSafetyService.class);

    public enum Outcome { CHECKED_SAFE, NOT_CHECKED }

    private final UrlSafetyChecker checker;
    private final List<String> blockedDomains;

    public UrlSafetyService(UrlSafetyChecker checker, SafetyProperties properties) {
        this.checker = checker;
        this.blockedDomains = properties.blockedDomains().stream()
                .map(domain -> domain.trim().toLowerCase(Locale.ROOT))
                .filter(domain -> !domain.isEmpty())
                .toList();
    }

    /** @throws InvalidUrlRequestException if the URL is blocked or known to be malicious */
    public Outcome assertAllowed(String url) {
        String host = hostOf(url);
        if (isBlockedDomain(host)) {
            throw new InvalidUrlRequestException(
                    "Links to other URL shorteners (" + host + ") aren't allowed. Use the final destination instead.");
        }
        if (!checker.enabled()) {
            return Outcome.NOT_CHECKED;
        }
        Map<String, String> threats;
        try {
            threats = checker.findThreats(List.of(url));
        } catch (SafetyCheckUnavailableException e) {
            log.warn("Safety check skipped, link accepted unchecked: {}", e.getMessage());
            return Outcome.NOT_CHECKED;
        }
        String threat = threats.get(url);
        if (threat != null) {
            throw new InvalidUrlRequestException(
                    "This URL is flagged as " + describe(threat) + " by Google Safe Browsing, so it can't be shortened.");
        }
        return Outcome.CHECKED_SAFE;
    }

    public boolean isBlockedDomain(String host) {
        if (host == null) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        return blockedDomains.stream()
                .anyMatch(domain -> normalized.equals(domain) || normalized.endsWith("." + domain));
    }

    public static String describe(String threatType) {
        return switch (threatType) {
            case "SOCIAL_ENGINEERING" -> "phishing";
            case "MALWARE" -> "malware";
            case "UNWANTED_SOFTWARE" -> "unwanted software";
            case "POTENTIALLY_HARMFUL_APPLICATION" -> "a potentially harmful app";
            default -> "unsafe";
        };
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
