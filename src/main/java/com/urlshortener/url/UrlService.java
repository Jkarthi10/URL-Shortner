package com.urlshortener.url;

import com.urlshortener.common.ApiException;
import com.urlshortener.id.ShortCodeGenerator;
import com.urlshortener.id.SnowflakeIdGenerator;
import com.urlshortener.safety.UrlSafetyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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
    public static final Pattern SHORT_CODE = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

    /** Aliases that would shadow (or be confused with) our own endpoints and pages. */
    static final Set<String> RESERVED_ALIASES = Set.of(
            "api", "actuator", "admin", "health", "error", "login", "logout", "signup", "account",
            "report", "static", "assets", "docs", "swagger-ui", "v3", "metrics");

    private static final int MAX_GENERATION_ATTEMPTS = 3;
    public static final int MAX_PAGE_SIZE = 100;

    private final ShortUrlRepository repository;
    private final UrlCache cache;
    private final LinkCacheInvalidator invalidator;
    private final ShortCodeGenerator codes;
    private final SnowflakeIdGenerator ids;
    private final UrlValidator urlValidator;
    private final UrlSafetyService safety;
    private final Clock clock;

    public UrlService(ShortUrlRepository repository, UrlCache cache, LinkCacheInvalidator invalidator,
                      ShortCodeGenerator codes, SnowflakeIdGenerator ids, UrlValidator urlValidator,
                      UrlSafetyService safety, Clock clock) {
        this.repository = repository;
        this.cache = cache;
        this.invalidator = invalidator;
        this.codes = codes;
        this.ids = ids;
        this.urlValidator = urlValidator;
        this.safety = safety;
        this.clock = clock;
    }

    /** @param ownerId the signed-in creator, or null for an anonymous link */
    public record CreateCommand(String longUrl, String customAlias, Instant expiresAt, RedirectType redirectType,
                                Long ownerId) {

        public CreateCommand(String longUrl, String customAlias, Instant expiresAt, RedirectType redirectType) {
            this(longUrl, customAlias, expiresAt, redirectType, null);
        }
    }

    /** Fields left null are unchanged. {@code removeExpiry} makes the link permanent again. */
    public record UpdateCommand(String longUrl, Instant expiresAt, boolean removeExpiry) {
    }

    public record Resolution(RedirectTarget target, boolean cacheHit) {
    }

    // ---- Create ---------------------------------------------------------------------------

    public ShortUrl create(CreateCommand command) {
        String longUrl = urlValidator.validate(command.longUrl());
        RedirectType redirectType = command.redirectType() == null ? RedirectType.TEMPORARY : command.redirectType();
        Instant now = clock.instant();
        validateExpiry(command.expiresAt(), redirectType, now);
        UrlSafetyService.Outcome safetyOutcome = safety.assertAllowed(longUrl);
        Instant checkedAt = safetyOutcome == UrlSafetyService.Outcome.CHECKED_SAFE ? now : null;

        boolean hasAlias = command.customAlias() != null && !command.customAlias().isBlank();
        ShortUrl saved = hasAlias
                ? createWithAlias(command.customAlias().trim(), longUrl, redirectType, now, command, checkedAt)
                : createWithGeneratedCode(longUrl, redirectType, now, command, checkedAt);

        // The code may be sitting in the negative cache (someone tried it before it existed).
        invalidator.invalidate(saved.getShortCode());
        return saved;
    }

    private ShortUrl createWithAlias(String alias, String longUrl, RedirectType type, Instant now,
                                     CreateCommand command, Instant checkedAt) {
        if (!ALIAS.matcher(alias).matches()) {
            throw new InvalidUrlRequestException("customAlias must be 3-32 characters of letters, digits, '-' or '_'");
        }
        if (RESERVED_ALIASES.contains(alias.toLowerCase(Locale.ROOT))) {
            throw new AliasUnavailableException(alias, "reserved");
        }
        if (repository.existsByShortCode(alias)) {
            throw new AliasUnavailableException(alias, "already taken");
        }
        ShortUrl url = new ShortUrl(ids.nextId(), alias, longUrl, true, type, now, command.expiresAt(), command.ownerId());
        url.markSafetyChecked(checkedAt);
        try {
            return repository.saveAndFlush(url);
        } catch (DataIntegrityViolationException e) {
            // Another request claimed the alias between our check and our insert.
            throw new AliasUnavailableException(alias, "already taken");
        }
    }

    private ShortUrl createWithGeneratedCode(String longUrl, RedirectType type, Instant now,
                                             CreateCommand command, Instant checkedAt) {
        for (int attempt = 1; ; attempt++) {
            ShortCodeGenerator.GeneratedCode generated = codes.next();
            ShortUrl url = new ShortUrl(generated.id(), generated.code(), longUrl, false, type, now,
                    command.expiresAt(), command.ownerId());
            url.markSafetyChecked(checkedAt);
            try {
                return repository.saveAndFlush(url);
            } catch (DataIntegrityViolationException e) {
                // Codes from distinct IDs never collide with each other; this only happens if someone picked
                // the same string as a custom alias (or after the code secret was rotated).
                if (attempt >= MAX_GENERATION_ATTEMPTS) {
                    throw e;
                }
                log.warn("Generated code {} collided with an existing code; retrying", generated.code());
            }
        }
    }

    // ---- Redirect (cache-aside) -----------------------------------------------------------

    /**
     * Cache-aside read path: Redis first, then PostgreSQL, then populate Redis.
     * Unknown codes are negatively cached; expired and disabled links are never cached.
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

    private Resolution loadAndCache(String shortCode, Instant now) {
        ShortUrl url = repository.findByShortCode(shortCode).orElse(null);
        if (url == null) {
            cache.putNotFound(shortCode);
            throw new ShortUrlNotFoundException(shortCode);
        }
        if (url.isDisabled()) {
            throw new ShortUrlDisabledException(shortCode);
        }
        if (url.isExpired(now)) {
            throw new ShortUrlExpiredException(shortCode);
        }
        RedirectTarget target = RedirectTarget.from(url);
        cache.put(shortCode, target);
        return new Resolution(target, false);
    }

    // ---- Reading and managing links -------------------------------------------------------

    public ShortUrl getDetails(String shortCode) {
        return repository.findByShortCode(shortCode)
                .orElseThrow(() -> new ShortUrlNotFoundException(shortCode));
    }

    public Page<ShortUrl> listOwnedBy(long ownerId, int page, int size) {
        int safeSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        return repository.findByOwnerIdOrderByIdDesc(ownerId, PageRequest.of(Math.max(page, 0), safeSize));
    }

    public ShortUrl update(String shortCode, UpdateCommand command, Requester requester) {
        ShortUrl url = requireManageable(shortCode, requester);
        if (url.isDisabled() && !requester.admin()) {
            throw ApiException.forbidden("This link has been disabled, so it can't be edited. You can still delete it.");
        }
        boolean changed = false;
        Instant now = clock.instant();

        if (command.longUrl() != null) {
            if (url.getRedirectType() == RedirectType.PERMANENT) {
                throw new InvalidUrlRequestException(
                        "A PERMANENT (301) link can't change destination: browsers have cached the old one.");
            }
            String longUrl = urlValidator.validate(command.longUrl());
            UrlSafetyService.Outcome outcome = safety.assertAllowed(longUrl);
            url.changeDestination(longUrl);
            url.markSafetyChecked(outcome == UrlSafetyService.Outcome.CHECKED_SAFE ? now : null);
            changed = true;
        }
        if (command.removeExpiry()) {
            url.changeExpiry(null);
            changed = true;
        } else if (command.expiresAt() != null) {
            validateExpiry(command.expiresAt(), url.getRedirectType(), now);
            url.changeExpiry(command.expiresAt());
            changed = true;
        }
        if (!changed) {
            throw ApiException.badRequest("Nothing to update. Send longUrl, expiresAt or removeExpiry.");
        }

        ShortUrl saved = repository.save(url);
        invalidator.invalidate(shortCode);
        return saved;
    }

    public void delete(String shortCode, Requester requester) {
        ShortUrl url = requireManageable(shortCode, requester);
        repository.delete(url);
        invalidator.invalidate(shortCode);
        log.info("Short URL {} deleted by user {}", shortCode, requester.userId());
    }

    /** The link, if the requester owns it or is an admin; otherwise 404 or 403. */
    public ShortUrl getManageable(String shortCode, Requester requester) {
        return requireManageable(shortCode, requester);
    }

    private ShortUrl requireManageable(String shortCode, Requester requester) {
        ShortUrl url = getDetails(shortCode);
        if (!requester.admin() && !url.isOwnedBy(requester.userId())) {
            throw ApiException.forbidden("You can only change links you created while signed in.");
        }
        return url;
    }

    private static void validateExpiry(Instant expiresAt, RedirectType type, Instant now) {
        if (expiresAt == null) {
            return;
        }
        if (!expiresAt.isAfter(now)) {
            throw new InvalidUrlRequestException("expiresAt must be in the future");
        }
        if (type == RedirectType.PERMANENT) {
            throw new InvalidUrlRequestException(
                    "A PERMANENT (301) redirect cannot expire: browsers cache it indefinitely. Use TEMPORARY (302).");
        }
    }
}
