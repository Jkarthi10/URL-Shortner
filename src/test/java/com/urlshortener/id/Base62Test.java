package com.urlshortener.id;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Base62Test {

    @ParameterizedTest
    @CsvSource({
            "0, 0",
            "9, 9",
            "10, a",
            "35, z",
            "36, A",
            "61, Z",
            "62, 10",
            "3843, ZZ",
            "3844, 100"
    })
    void encodesKnownValues(long value, String expected) {
        assertThat(Base62.encode(value)).isEqualTo(expected);
        assertThat(Base62.decode(expected)).isEqualTo(value);
    }

    @Test
    void roundTripsRandomValues() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < 10_000; i++) {
            long value = random.nextLong(0, Long.MAX_VALUE);
            assertThat(Base62.decode(Base62.encode(value))).isEqualTo(value);
        }
    }

    @Test
    void largestLongFitsInElevenCharacters() {
        String encoded = Base62.encode(Long.MAX_VALUE);
        assertThat(encoded).hasSize(11);
        assertThat(Base62.decode(encoded)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void outputUsesOnlyUrlSafeCharacters() {
        assertThat(Base62.encode(Long.MAX_VALUE)).matches("^[0-9a-zA-Z]+$");
    }

    @Test
    void rejectsNegativeValues() {
        assertThatThrownBy(() -> Base62.encode(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc-def", "abc_def", "héllo", "ZZZZZZZZZZZ", "000000000000"})
    void rejectsInvalidOrOverflowingInput(String input) {
        assertThatThrownBy(() -> Base62.decode(input)).isInstanceOf(IllegalArgumentException.class);
    }
}
