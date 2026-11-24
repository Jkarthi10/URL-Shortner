package com.urlshortener.url;

import com.urlshortener.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UrlValidatorTest {

    private final UrlValidator validator = new UrlValidator(new AppProperties(
            "https://sho.rt",
            new AppProperties.Snowflake(0, Instant.parse("2026-01-01T00:00:00Z")),
            new AppProperties.Cache(Duration.ofHours(1), Duration.ofSeconds(60)),
            new AppProperties.RateLimit(false, Map.of()),
            new AppProperties.Cleanup(false, Duration.ofDays(30), 1000)));

    @ParameterizedTest
    @ValueSource(strings = {
            "https://example.com",
            "http://example.com/path?query=1#fragment",
            "HTTPS://Example.com/Mixed/Case",
            "https://sub.domain.example.co.uk:8443/a/b",
            "https://192.0.2.10/resource"
    })
    void acceptsAbsoluteHttpUrls(String url) {
        assertThat(validator.validate(url)).isEqualTo(url);
    }

    @Test
    void trimsWhitespace() {
        assertThat(validator.validate("  https://example.com  ")).isEqualTo("https://example.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "example.com",
            "ftp://example.com/file",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "mailto:someone@example.com",
            "http://",
            "https://exa mple.com",
            "https://sho.rt/abc123"
    })
    void rejectsUnsafeOrMalformedUrls(String url) {
        assertThatThrownBy(() -> validator.validate(url)).isInstanceOf(InvalidUrlRequestException.class);
    }

    @Test
    void rejectsOverlyLongUrls() {
        String url = "https://example.com/" + "a".repeat(UrlValidator.MAX_LENGTH);
        assertThatThrownBy(() -> validator.validate(url)).isInstanceOf(InvalidUrlRequestException.class);
    }
}
