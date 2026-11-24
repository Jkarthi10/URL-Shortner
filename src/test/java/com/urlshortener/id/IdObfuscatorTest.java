package com.urlshortener.id;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdObfuscatorTest {

    private static final String SECRET = "test-secret-0123456789-abcdefghij-XYZ";
    private final IdObfuscator obfuscator = new IdObfuscator(SECRET);

    @Test
    void isReversible() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < 20_000; i++) {
            long id = random.nextLong(0, Long.MAX_VALUE);
            assertThat(obfuscator.reveal(obfuscator.obfuscate(id))).isEqualTo(id);
        }
        for (long edge : new long[]{0, 1, Integer.MAX_VALUE, (1L << 32), Long.MAX_VALUE - 1, Long.MAX_VALUE}) {
            assertThat(obfuscator.reveal(obfuscator.obfuscate(edge))).isEqualTo(edge);
        }
    }

    @Test
    void neverProducesDuplicatesOrNegatives() {
        // Consecutive IDs: the worst case for a weak shuffle.
        Set<Long> seen = new HashSet<>();
        long start = 116_756_792_154_787_840L; // a real Snowflake ID from November 2026
        for (long id = start; id < start + 100_000; id++) {
            long code = obfuscator.obfuscate(id);
            assertThat(code).isNotNegative();
            assertThat(seen.add(code)).as("duplicate output for %d", id).isTrue();
        }
    }

    @Test
    void consecutiveIdsLookUnrelated() {
        long start = 116_756_792_154_787_840L;
        List<Long> outputs = new ArrayList<>();
        for (long id = start; id < start + 1_000; id++) {
            outputs.add(obfuscator.obfuscate(id));
        }
        // Not monotonic: roughly half of neighbours should go "down".
        long decreases = 0;
        for (int i = 1; i < outputs.size(); i++) {
            if (outputs.get(i) < outputs.get(i - 1)) {
                decreases++;
            }
        }
        assertThat(decreases).isBetween(400L, 600L);

        // Flipping the lowest input bit flips ~half of the 63 output bits (avalanche).
        long totalBitsChanged = 0;
        for (long id = start; id < start + 1_000; id++) {
            totalBitsChanged += Long.bitCount(obfuscator.obfuscate(id) ^ obfuscator.obfuscate(id ^ 1));
        }
        double averageBitsChanged = totalBitsChanged / 1_000.0;
        assertThat(averageBitsChanged).isBetween(26.0, 37.0);
    }

    @Test
    void differentSecretsGiveDifferentCodes() {
        IdObfuscator other = new IdObfuscator(SECRET + "-rotated");
        int same = 0;
        for (long id = 1; id <= 1_000; id++) {
            if (obfuscator.obfuscate(id) == other.obfuscate(id)) {
                same++;
            }
        }
        assertThat(same).isZero();
    }

    @Test
    void rejectsShortSecretsAndNegativeInput() {
        assertThatThrownBy(() -> new IdObfuscator("too-short")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> obfuscator.obfuscate(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void generatorProducesFixedLengthUnguessableCodes() {
        ShortCodeGenerator generator = new ShortCodeGenerator(
                new SnowflakeIdGenerator(1, Instant.parse("2026-01-01T00:00:00Z")), obfuscator);

        Set<String> codes = new HashSet<>();
        String previous = null;
        int sharedPrefixes = 0;
        for (int i = 0; i < 5_000; i++) {
            ShortCodeGenerator.GeneratedCode generated = generator.next();
            assertThat(generated.code()).hasSize(ShortCodeGenerator.CODE_LENGTH).matches("^[0-9a-zA-Z]+$");
            assertThat(Base62.decode(generated.code())).isEqualTo(obfuscator.obfuscate(generated.id()));
            codes.add(generated.code());
            if (previous != null && previous.regionMatches(0, generated.code(), 0, 4)) {
                sharedPrefixes++;
            }
            previous = generated.code();
        }
        assertThat(codes).hasSize(5_000);
        // Plain Base62(Snowflake) codes made in the same second share their first ~6 characters.
        // Obfuscated codes almost never share even 4.
        assertThat(sharedPrefixes).isLessThan(5);
    }

    @Test
    void base62PaddingKeepsValuesAndLength() {
        assertThat(Base62.encode(0, 11)).isEqualTo("00000000000");
        assertThat(Base62.encode(61, 11)).isEqualTo("0000000000Z");
        assertThat(Base62.decode(Base62.encode(12345, 11))).isEqualTo(12345);
        assertThat(Base62.encode(Long.MAX_VALUE, 11)).hasSize(11);
    }
}
