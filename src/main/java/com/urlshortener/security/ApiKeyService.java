package com.urlshortener.security;

import com.urlshortener.common.ApiException;
import com.urlshortener.config.AuthProperties;
import com.urlshortener.id.SnowflakeIdGenerator;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Personal API keys for scripts and integrations.
 *
 * <p>Format: {@code usk_} + 43 URL-safe characters (32 random bytes). The prefix makes leaked keys easy
 * to recognize (and to scan for in code). Only the SHA-256 hash is stored, so a database leak doesn't
 * leak usable keys; the plaintext is returned exactly once, at creation.
 */
@Service
public class ApiKeyService {

    public static final String KEY_PREFIX = "usk_";
    private static final int PREFIX_LENGTH = 12;
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiKeyRepository keys;
    private final AppUserRepository users;
    private final AppUserDetailsService userDetails;
    private final SnowflakeIdGenerator ids;
    private final AuthProperties authProperties;
    private final Clock clock;

    public ApiKeyService(ApiKeyRepository keys, AppUserRepository users, AppUserDetailsService userDetails,
                         SnowflakeIdGenerator ids, AuthProperties authProperties, Clock clock) {
        this.keys = keys;
        this.users = users;
        this.userDetails = userDetails;
        this.ids = ids;
        this.authProperties = authProperties;
        this.clock = clock;
    }

    public record CreatedKey(ApiKey key, String plaintext) {
    }

    public CreatedKey create(long userId, String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw ApiException.badRequest("Give the key a name of 1-64 characters, e.g. \"CI pipeline\".");
        }
        if (keys.countByUserIdAndRevokedAtIsNull(userId) >= authProperties.maxApiKeysPerUser()) {
            throw ApiException.badRequest("You already have " + authProperties.maxApiKeysPerUser()
                    + " active API keys. Revoke one before creating another.");
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String plaintext = KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(random);

        ApiKey key = new ApiKey(ids.nextId(), userId, trimmed, plaintext.substring(0, PREFIX_LENGTH),
                sha256(plaintext), clock.instant());
        keys.save(key);
        return new CreatedKey(key, plaintext);
    }

    public List<ApiKey> listActive(long userId) {
        return keys.findByUserIdAndRevokedAtIsNullOrderByIdDesc(userId);
    }

    public void revoke(long userId, long keyId) {
        ApiKey key = keys.findByIdAndUserId(keyId, userId)
                .filter(k -> !k.isRevoked())
                .orElseThrow(() -> ApiException.notFound("API key not found", "No active API key with that id."));
        key.revoke(clock.instant());
        keys.save(key);
    }

    /** Resolves a presented key to its owner, or empty if it's unknown or revoked. */
    public Optional<UserPrincipal> authenticate(String presentedKey) {
        if (presentedKey == null || !presentedKey.startsWith(KEY_PREFIX)) {
            return Optional.empty();
        }
        return keys.findByKeyHashAndRevokedAtIsNull(sha256(presentedKey))
                .flatMap(key -> {
                    Instant now = clock.instant();
                    keys.touch(key.getId(), now, now.minus(TOUCH_INTERVAL));
                    return users.findById(key.getUserId());
                })
                .map(user -> {
                    UserPrincipal principal = userDetails.toPrincipal(user);
                    principal.eraseCredentials();
                    return principal;
                });
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
