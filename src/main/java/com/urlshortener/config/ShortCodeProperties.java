package com.urlshortener.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param secret key for shuffling Snowflake IDs into short codes. Keep it secret: anyone holding it can
 *               map codes back to IDs and enumerate links. Rotating it is safe (existing codes are
 *               stored, and the rare clash of a new code with an old one is retried).
 */
@Validated
@ConfigurationProperties(prefix = "app.short-code")
public record ShortCodeProperties(@NotBlank @Size(min = 32) String secret) {
}
