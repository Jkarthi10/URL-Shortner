package com.urlshortener.web;

import com.urlshortener.url.RedirectType;
import com.urlshortener.url.UrlService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * @param longUrl      destination, absolute http(s) URL
 * @param customAlias  optional vanity code, e.g. {@code my-launch}
 * @param expiresAt    optional ISO-8601 instant after which the link answers 410 Gone
 * @param redirectType PERMANENT (301) or TEMPORARY (302, default)
 */
public record CreateShortUrlRequest(
        @NotBlank @Size(max = 2048) String longUrl,
        @Pattern(regexp = UrlService.ALIAS_REGEX,
                message = "must be 3-32 characters of letters, digits, '-' or '_'") String customAlias,
        Instant expiresAt,
        RedirectType redirectType) {
}
