package com.urlshortener.web;

import com.urlshortener.url.RedirectType;
import com.urlshortener.url.ShortUrl;

import java.time.Instant;

public record ShortUrlResponse(
        String shortCode,
        String shortUrl,
        String longUrl,
        boolean customAlias,
        RedirectType redirectType,
        int redirectStatus,
        Instant createdAt,
        Instant expiresAt) {

    static ShortUrlResponse from(ShortUrl url, String baseUrl) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return new ShortUrlResponse(
                url.getShortCode(),
                base + "/" + url.getShortCode(),
                url.getLongUrl(),
                url.isCustomAlias(),
                url.getRedirectType(),
                url.getRedirectType().status().value(),
                url.getCreatedAt(),
                url.getExpiresAt());
    }
}
