package com.urlshortener.web;

import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * PATCH body: send only what changes.
 *
 * @param longUrl      new destination (TEMPORARY links only)
 * @param expiresAt    new expiry time
 * @param removeExpiry true to make the link never expire
 */
public record UpdateShortUrlRequest(
        @Size(max = 2048) String longUrl,
        Instant expiresAt,
        Boolean removeExpiry) {
}
