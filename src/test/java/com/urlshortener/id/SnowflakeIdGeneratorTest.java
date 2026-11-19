package com.urlshortener.id;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnowflakeIdGeneratorTest {

    private static final Instant EPOCH = Instant.parse("2026-01-01T00:00:00Z");
    private static final long T0 = EPOCH.toEpochMilli() + 1_000_000;

    @Test
    void packsTimestampMachineIdAndSequence() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(42, EPOCH, () -> T0);

        long first = generator.nextId();
        long second = generator.nextId();

        SnowflakeIdGenerator.Parts parts = generator.parse(first);
        assertThat(parts.timestamp()).isEqualTo(Instant.ofEpochMilli(T0));
        assertThat(parts.machineId()).isEqualTo(42);
        assertThat(parts.sequence()).isZero();
        assertThat(generator.parse(second).sequence()).isEqualTo(1);
    }

    @Test
    void sequenceResetsWhenTheMillisecondChanges() {
        AtomicLong now = new AtomicLong(T0);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, EPOCH, now::get);

        generator.nextId();
        generator.nextId();
        now.incrementAndGet();
        long id = generator.nextId();

        assertThat(generator.parse(id).sequence()).isZero();
        assertThat(generator.parse(id).timestamp()).isEqualTo(Instant.ofEpochMilli(T0 + 1));
    }

    @Test
    void waitsForNextMillisecondWhenSequenceIsExhausted() {
        int perMillisecond = (int) SnowflakeIdGenerator.MAX_SEQUENCE + 1; // 4096
        AtomicLong calls = new AtomicLong();
        // The constructor reads the clock once, then one read per ID. Keep the clock frozen until the
        // 4097th ID forces the generator to spin, then let time move forward.
        LongSupplier clock = () -> calls.incrementAndGet() <= 1 + perMillisecond + 1 ? T0 : T0 + 1;
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(7, EPOCH, clock);

        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < perMillisecond; i++) {
            ids.add(generator.nextId());
        }
        long overflow = generator.nextId();

        assertThat(ids).hasSize(perMillisecond).doesNotContain(overflow);
        assertThat(generator.parse(overflow).timestamp()).isEqualTo(Instant.ofEpochMilli(T0 + 1));
        assertThat(generator.parse(overflow).sequence()).isZero();
    }

    @Test
    void waitsOutSmallBackwardsClockDrift() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, EPOCH, sequenceClock(T0, T0, T0 - 3, T0));

        long first = generator.nextId();
        long second = generator.nextId();

        assertThat(second).isGreaterThan(first);
    }

    @Test
    void failsFastOnLargeBackwardsClockJump() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, EPOCH, sequenceClock(T0, T0, T0 - 1_000));

        generator.nextId();

        assertThatThrownBy(generator::nextId)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Clock moved backwards");
    }

    @Test
    void rejectsOutOfRangeMachineIds() {
        assertThatThrownBy(() -> new SnowflakeIdGenerator(-1, EPOCH)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SnowflakeIdGenerator(1024, EPOCH)).isInstanceOf(IllegalArgumentException.class);
        new SnowflakeIdGenerator(SnowflakeIdGenerator.MAX_MACHINE_ID, EPOCH); // 1023 is fine
    }

    @Test
    void rejectsEpochInTheFuture() {
        assertThatThrownBy(() -> new SnowflakeIdGenerator(1, Instant.now().plusSeconds(3600)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void idsFromDifferentMachinesNeverCollide() {
        SnowflakeIdGenerator a = new SnowflakeIdGenerator(1, EPOCH, () -> T0);
        SnowflakeIdGenerator b = new SnowflakeIdGenerator(2, EPOCH, () -> T0);

        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            ids.add(a.nextId());
            ids.add(b.nextId());
        }

        assertThat(ids).hasSize(2000);
    }

    @Test
    void generatesUniqueIncreasingIdsUnderConcurrency() throws Exception {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(5, EPOCH);
        int threads = 8;
        int perThread = 25_000;
        Set<Long> all = ConcurrentHashMap.newKeySet();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                results.add(pool.submit(() -> {
                    long previous = -1;
                    for (int i = 0; i < perThread; i++) {
                        long id = generator.nextId();
                        if (id <= previous) {
                            return false; // must be strictly increasing within a thread
                        }
                        previous = id;
                        all.add(id);
                    }
                    return true;
                }));
            }
            for (Future<Boolean> result : results) {
                assertThat(result.get()).isTrue();
            }
        }

        assertThat(all).hasSize(threads * perThread);
    }

    @Test
    void currentIdsEncodeToShortCodes() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1023, EPOCH);
        String code = Base62.encode(generator.nextId());
        // Max machine id, decades after the epoch would still be <= 11 chars; today it's ~10.
        assertThat(code.length()).isBetween(8, 11);
    }

    /** A clock that returns the given readings in order, then repeats the last one forever. */
    private static LongSupplier sequenceClock(long... readings) {
        Deque<Long> queue = new ArrayDeque<>();
        for (long reading : readings) {
            queue.add(reading);
        }
        return () -> queue.size() > 1 ? queue.poll() : queue.peek();
    }
}
