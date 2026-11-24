package com.urlshortener.url;

import com.urlshortener.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UrlCacheTest {

    @Test
    void encodingRoundTripsEvenWhenUrlContainsTheDelimiter() {
        RedirectTarget target = new RedirectTarget(
                "https://example.com/search?q=a|b|c", RedirectType.TEMPORARY, Instant.ofEpochMilli(1_800_000_000_000L));

        assertThat(UrlCache.decode(UrlCache.encode(target))).isEqualTo(target);
    }

    @Test
    void encodingRoundTripsLinksWithoutExpiry() {
        RedirectTarget target = new RedirectTarget("https://example.com", RedirectType.PERMANENT, null);

        assertThat(UrlCache.encode(target)).isEqualTo("P|-|https://example.com");
        assertThat(UrlCache.decode("P|-|https://example.com")).isEqualTo(target);
    }

    @Test
    void redisOutageIsTreatedAsACacheMissNotAnError() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Connection refused"));
        when(redis.delete("url:abc")).thenThrow(new RedisConnectionFailureException("Connection refused"));
        UrlCache cache = new UrlCache(redis, properties(), Clock.systemUTC());

        assertThat(cache.get("abc")).isInstanceOf(UrlCache.Miss.class);
        assertThatNoException().isThrownBy(() -> {
            cache.put("abc", new RedirectTarget("https://example.com", RedirectType.TEMPORARY, null));
            cache.putNotFound("abc");
            cache.evict("abc");
        });
    }

    private static AppProperties properties() {
        return new AppProperties(
                "http://localhost:8080",
                new AppProperties.Snowflake(0, Instant.parse("2026-01-01T00:00:00Z")),
                new AppProperties.Cache(Duration.ofHours(24), Duration.ofSeconds(60)),
                new AppProperties.RateLimit(false, Map.of()),
                new AppProperties.Cleanup(false, Duration.ofDays(30), 1000));
    }
}
