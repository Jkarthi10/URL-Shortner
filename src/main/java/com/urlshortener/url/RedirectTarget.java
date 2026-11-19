package com.urlshortener.url;

import java.time.Instant;

/** The minimal data needed to serve a redirect. This is what gets cached in Redis. */
public record RedirectTarget(String longUrl, RedirectType redirectType, Instant expiresAt) {

    static RedirectTarget from(ShortUrl url) {
        return new RedirectTarget(url.getLongUrl(), url.getRedirectType(), url.getExpiresAt());
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }
}
