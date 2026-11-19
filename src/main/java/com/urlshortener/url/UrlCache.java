package com.urlshortener.url;

import com.urlshortener.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Redis side of the cache-aside pattern for redirects.
 *
 * <p>Key: {@code url:<shortCode>} (Redis String). Value: {@code <P|T>|<expiresAtMillis or ->|<longUrl>}.
 * The long URL goes last so it may contain the delimiter. A not-found marker is stored under the same key,
 * so one GET answers "hit", "known missing", or "miss".
 *
 * <p>Redis is a cache, not the source of truth: every Redis failure is logged and treated as a miss,
 * so redirects keep working (more slowly) from PostgreSQL if Redis is down.
 */
@Component
public class UrlCache {

    private static final Logger log = LoggerFactory.getLogger(UrlCache.class);

    static final String KEY_PREFIX = "url:";
    static final String NOT_FOUND_MARKER = "!";
    private static final String NO_EXPIRY = "-";

    private final StringRedisTemplate redis;
    private final AppProperties.Cache config;
    private final Clock clock;

    public UrlCache(StringRedisTemplate redis, AppProperties properties, Clock clock) {
        this.redis = redis;
        this.config = properties.cache();
        this.clock = clock;
    }

    public sealed interface Lookup permits Hit, KnownMissing, Miss {
    }

    public record Hit(RedirectTarget target) implements Lookup {
    }

    public record KnownMissing() implements Lookup {
    }

    public record Miss() implements Lookup {
    }

    public Lookup get(String shortCode) {
        try {
            String value = redis.opsForValue().get(key(shortCode));
            if (value == null) {
                return new Miss();
            }
            if (NOT_FOUND_MARKER.equals(value)) {
                return new KnownMissing();
            }
            return new Hit(decode(value));
        } catch (DataAccessException e) {
            log.warn("Redis GET failed for {}; falling back to the database: {}", shortCode, e.getMessage());
            return new Miss();
        } catch (IllegalArgumentException e) {
            log.warn("Corrupt cache entry for {}; ignoring it: {}", shortCode, e.getMessage());
            return new Miss();
        }
    }

    /** Caches a resolved link. The TTL never outlives the link itself, so the cache can't serve an expired link. */
    public void put(String shortCode, RedirectTarget target) {
        Duration ttl = jitter(config.ttl());
        if (target.expiresAt() != null) {
            Duration remaining = Duration.between(clock.instant(), target.expiresAt());
            if (remaining.isNegative() || remaining.isZero()) {
                return;
            }
            ttl = ttl.compareTo(remaining) < 0 ? ttl : remaining;
        }
        set(shortCode, encode(target), ttl);
    }

    /** Negative caching: remembers unknown codes briefly so scanners can't hammer PostgreSQL. */
    public void putNotFound(String shortCode) {
        set(shortCode, NOT_FOUND_MARKER, config.negativeTtl());
    }

    public void evict(String shortCode) {
        try {
            redis.delete(key(shortCode));
        } catch (DataAccessException e) {
            log.warn("Redis DEL failed for {}: {}", shortCode, e.getMessage());
        }
    }

    private void set(String shortCode, String value, Duration ttl) {
        try {
            redis.opsForValue().set(key(shortCode), value, ttl);
        } catch (DataAccessException e) {
            log.warn("Redis SET failed for {}: {}", shortCode, e.getMessage());
        }
    }

    static String key(String shortCode) {
        return KEY_PREFIX + shortCode;
    }

    static String encode(RedirectTarget target) {
        String type = target.redirectType() == RedirectType.PERMANENT ? "P" : "T";
        String expiry = target.expiresAt() == null ? NO_EXPIRY : Long.toString(target.expiresAt().toEpochMilli());
        return type + "|" + expiry + "|" + target.longUrl();
    }

    static RedirectTarget decode(String value) {
        String[] parts = value.split("\\|", 3);
        if (parts.length != 3) {
            throw new IllegalArgumentException("expected 3 fields");
        }
        RedirectType type = switch (parts[0]) {
            case "P" -> RedirectType.PERMANENT;
            case "T" -> RedirectType.TEMPORARY;
            default -> throw new IllegalArgumentException("unknown redirect type " + parts[0]);
        };
        Instant expiresAt = NO_EXPIRY.equals(parts[1]) ? null : Instant.ofEpochMilli(Long.parseLong(parts[1]));
        return new RedirectTarget(parts[2], type, expiresAt);
    }

    /** +/-10% jitter so links cached at the same moment don't all expire (and stampede the DB) together. */
    private static Duration jitter(Duration ttl) {
        double factor = ThreadLocalRandom.current().nextDouble(0.9, 1.1);
        return Duration.ofMillis(Math.max(1, (long) (ttl.toMillis() * factor)));
    }
}
