package com.urlshortener.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.urlshortener.url.RedirectType;
import com.urlshortener.url.ShortUrl;

import java.time.Instant;

/**
 * @param status ACTIVE, EXPIRED or DISABLED
 * @param clicks all-time clicks; only filled in for the link's owner ("My links"), left out elsewhere
 */
public record ShortUrlResponse(
        String shortCode,
        String shortUrl,
        String longUrl,
        boolean customAlias,
        RedirectType redirectType,
        int redirectStatus,
        Instant createdAt,
        Instant expiresAt,
        ShortUrl.Status status,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long clicks) {

    static ShortUrlResponse from(ShortUrl url, String baseUrl, Instant now) {
        return from(url, baseUrl, now, null);
    }

    static ShortUrlResponse from(ShortUrl url, String baseUrl, Instant now, Long clicks) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return new ShortUrlResponse(
                url.getShortCode(),
                base + "/" + url.getShortCode(),
                url.getLongUrl(),
                url.isCustomAlias(),
                url.getRedirectType(),
                url.getRedirectType().status().value(),
                url.getCreatedAt(),
                url.getExpiresAt(),
                url.status(now),
                clicks);
    }
}
