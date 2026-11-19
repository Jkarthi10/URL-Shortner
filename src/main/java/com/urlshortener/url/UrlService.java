package com.urlshortener.url;

import com.urlshortener.id.Base62;
import com.urlshortener.id.SnowflakeIdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class UrlService {

    private static final Logger log = LoggerFactory.getLogger(UrlService.class);

    public static final String ALIAS_REGEX = "^[A-Za-z0-9_-]{3,32}$";
    private static final Pattern ALIAS = Pattern.compile(ALIAS_REGEX);
    /** Any code we could ever have issued: Base62 output or a custom alias. */
    private static final Pattern SHORT_CODE = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    /** Aliases that would shadow (or be confused with) our own endpoints. */
    static final Set<String> RESERVED_ALIASES = Set.of(
            "api", "actuator", "admin", "health", "error", "login", "logout",
            "static", "assets", "docs", "swagger-ui", "v3", "metrics");

    private static final int MAX_GENERATION_ATTEMPTS = 3;

    private final ShortUrlRepository repository;
    private final UrlCache cache;
    private final SnowflakeIdGenerator idGenerator;
    private final UrlValidator urlValidator;
    private final Clock clock;

    public UrlService(ShortUrlRepository repository, UrlCache cache, SnowflakeIdGenerator idGenerator,
                      UrlValidator urlValidator, Clock clock) {
        this.repository = repository;
        this.cache = cache;
        this.idGenerator = idGenerator;
        this.urlValidator = urlValidator;
        this.clock = clock;
    }

    public record CreateCommand(String longUrl, String customAlias, Instant expiresAt, RedirectType redirectType) {
    }

    public record Resolution(RedirectTarget target, boolean cacheHit) {
    }

    public ShortUrl create(CreateCommand command) {
        String longUrl = urlValidator.validate(command.longUrl());
        RedirectType redirectType = command.redirectType() == null ? RedirectType.TEMPORARY : command.redirectType();
        Instant now = clock.instant();
        Instant expiresAt = command.expiresAt();

        if (expiresAt != null) {
            if (!expiresAt.isAfter(now)) {
                throw new InvalidUrlRequestException("expiresAt must be in the future");
            }
            if (redirectType == RedirectType.PERMANENT) {
                throw new InvalidUrlRequestException(
                        "A PERMANENT (301) redirect cannot expire: browsers cache it indefinitely. Use TEMPORARY (302).");
            }
        }

        boolean hasAlias = command.customAlias() != null && !command.customAlias().isBlank();
        ShortUrl saved = hasAlias
                ? createWithAlias(command.customAlias().trim(), longUrl, redirectType, now, expiresAt)
                : createWithGeneratedCode(longUrl, redirectType, now, expiresAt);

        // The code may be sitting in the negative cache (someone tried it before it existed).
        cache.evict(saved.getShortCode());
        return saved;
    }

    /**
     * Cache-aside read path: Redis first, then PostgreSQL, then populate Redis.
     * Unknown codes are negatively cached; expired links answer 410 and are never cached.
     */
    public Resolution resolve(String shortCode) {
        if (shortCode == null || !SHORT_CODE.matcher(shortCode).matches()) {
            throw new ShortUrlNotFoundException(shortCode);
        }
        Instant now = clock.instant();

        return switch (cache.get(shortCode)) {
            case UrlCache.Hit(RedirectTarget target) -> {
                if (target.isExpired(now)) {
                    throw new ShortUrlExpiredException(shortCode);
                }
                yield new Resolution(target, true);
            }
            case UrlCache.KnownMissing ignored -> throw new ShortUrlNotFoundException(shortCode);
            case UrlCache.Miss ignored -> loadAndCache(shortCode, now);
        };
    }

    public ShortUrl getDetails(String shortCode) {
        return repository.findByShortCode(shortCode)
                .orElseThrow(() -> new ShortUrlNotFoundException(shortCode));
    }

    private Resolution loadAndCache(String shortCode, Instant now) {
        ShortUrl url = repository.findByShortCode(shortCode).orElse(null);
        if (url == null) {
            cache.putNotFound(shortCode);
            throw new ShortUrlNotFoundException(shortCode);
        }
        if (url.isExpired(now)) {
            throw new ShortUrlExpiredException(shortCode);
        }
        RedirectTarget target = RedirectTarget.from(url);
        cache.put(shortCode, target);
        return new Resolution(target, false);
    }

    private ShortUrl createWithAlias(String alias, String longUrl, RedirectType type, Instant now, Instant expiresAt) {
        if (!ALIAS.matcher(alias).matches()) {
            throw new InvalidUrlRequestException("customAlias must be 3-32 characters of letters, digits, '-' or '_'");
        }
        if (RESERVED_ALIASES.contains(alias.toLowerCase(Locale.ROOT))) {
            throw new AliasUnavailableException(alias, "reserved");
        }
        if (repository.existsByShortCode(alias)) {
            throw new AliasUnavailableException(alias, "already taken");
        }
        try {
            return repository.saveAndFlush(new ShortUrl(idGenerator.nextId(), alias, longUrl, true, type, now, expiresAt));
        } catch (DataIntegrityViolationException e) {
            // Another request claimed the alias between our check and our insert.
            throw new AliasUnavailableException(alias, "already taken");
        }
    }

    private ShortUrl createWithGeneratedCode(String longUrl, RedirectType type, Instant now, Instant expiresAt) {
        for (int attempt = 1; ; attempt++) {
            long id = idGenerator.nextId();
            String code = Base62.encode(id);
            try {
                return repository.saveAndFlush(new ShortUrl(id, code, longUrl, false, type, now, expiresAt));
            } catch (DataIntegrityViolationException e) {
                // Snowflake IDs never repeat, so this only happens if someone picked Base62(id) as a custom alias.
                if (attempt >= MAX_GENERATION_ATTEMPTS) {
                    throw e;
                }
                log.warn("Generated code {} collided with an existing alias; retrying", code);
            }
        }
    }
}
