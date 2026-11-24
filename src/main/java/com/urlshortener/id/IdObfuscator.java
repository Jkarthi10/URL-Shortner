package com.urlshortener.id;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * A keyed, reversible shuffle of non-negative longs (format-preserving encryption).
 *
 * <p>Snowflake IDs are time-ordered, so publishing them (even Base62-encoded) lets anyone walk to the
 * links created just before and after theirs. This class maps each ID to a value that looks random
 * without the secret, while staying a <em>bijection</em>: two different IDs can never produce the same
 * output, so short codes stay unique with no extra database checks.
 *
 * <p>How it works:
 * <ul>
 *   <li>A 4-round balanced Feistel network on 64 bits (two 32-bit halves). Each round mixes one half
 *       with HMAC-SHA256(secret, round, other half). Four rounds of a pseudo-random function give a
 *       strong pseudo-random permutation (Luby-Rackoff).</li>
 *   <li><em>Cycle walking</em> keeps results non-negative (63 bits): if a result has the top bit set,
 *       encrypt again until it doesn't. It is still a bijection on [0, 2^63), and takes ~2 passes on
 *       average.</li>
 * </ul>
 *
 * The database keeps the original time-ordered ID as the primary key; only the public code is shuffled.
 */
public final class IdObfuscator {

    private static final int ROUNDS = 4;
    private static final long LOW_32_BITS = 0xFFFF_FFFFL;
    private static final String ALGORITHM = "HmacSHA256";
    static final int MIN_SECRET_LENGTH = 32;

    private final ThreadLocal<Mac> mac;

    public IdObfuscator(String secret) {
        if (secret == null || secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException("Short-code secret must be at least " + MIN_SECRET_LENGTH + " characters");
        }
        SecretKeySpec key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM);
        this.mac = ThreadLocal.withInitial(() -> {
            try {
                Mac instance = Mac.getInstance(ALGORITHM);
                instance.init(key);
                return instance;
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("HmacSHA256 unavailable", e);
            }
        });
        mac.get(); // fail fast at startup if the JVM can't do HMAC-SHA256
    }

    public long obfuscate(long id) {
        requireNonNegative(id);
        long value = id;
        do {
            value = encrypt(value);
        } while (value < 0);
        return value;
    }

    public long reveal(long obfuscated) {
        requireNonNegative(obfuscated);
        long value = obfuscated;
        do {
            value = decrypt(value);
        } while (value < 0);
        return value;
    }

    private long encrypt(long value) {
        long left = value >>> 32;
        long right = value & LOW_32_BITS;
        for (int round = 0; round < ROUNDS; round++) {
            long next = left ^ roundFunction(round, right);
            left = right;
            right = next;
        }
        return (left << 32) | right;
    }

    private long decrypt(long value) {
        long left = value >>> 32;
        long right = value & LOW_32_BITS;
        for (int round = ROUNDS - 1; round >= 0; round--) {
            long previous = right ^ roundFunction(round, left);
            right = left;
            left = previous;
        }
        return (left << 32) | right;
    }

    /** HMAC-SHA256(secret, [round, half]) truncated to 32 bits. */
    private long roundFunction(int round, long half) {
        byte[] input = {
                (byte) round,
                (byte) (half >>> 24), (byte) (half >>> 16), (byte) (half >>> 8), (byte) half
        };
        byte[] digest = mac.get().doFinal(input);
        return ((digest[0] & 0xFFL) << 24) | ((digest[1] & 0xFFL) << 16) | ((digest[2] & 0xFFL) << 8) | (digest[3] & 0xFFL);
    }

    private static void requireNonNegative(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("Value must be non-negative: " + value);
        }
    }
}
