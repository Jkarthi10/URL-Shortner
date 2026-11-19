package com.urlshortener.id;

import java.time.Instant;
import java.util.function.LongSupplier;

/**
 * Snowflake-style 64-bit ID generator.
 *
 * <pre>
 *  0 | 41 bits: ms since custom epoch | 10 bits: machine id | 12 bits: sequence
 * </pre>
 *
 * <ul>
 *   <li>41 bits of milliseconds is about 69 years from the custom epoch.</li>
 *   <li>10 bits of machine id allows 1024 app instances generating IDs in parallel without coordination.</li>
 *   <li>12 bits of sequence allows 4096 IDs per millisecond per instance.</li>
 * </ul>
 *
 * IDs are unique across instances (as long as machine ids are unique) and roughly time-ordered,
 * which keeps B-tree inserts in PostgreSQL append-friendly.
 */
public final class SnowflakeIdGenerator {

    static final int SEQUENCE_BITS = 12;
    static final int MACHINE_ID_BITS = 10;
    static final int TIMESTAMP_BITS = 41;

    public static final long MAX_MACHINE_ID = (1L << MACHINE_ID_BITS) - 1;
    static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;
    static final long MAX_TIMESTAMP = (1L << TIMESTAMP_BITS) - 1;

    static final int MACHINE_ID_SHIFT = SEQUENCE_BITS;
    static final int TIMESTAMP_SHIFT = SEQUENCE_BITS + MACHINE_ID_BITS;

    /** Small backwards clock jumps (e.g. NTP adjustments) are waited out; larger ones fail fast. */
    static final long MAX_BACKWARDS_DRIFT_MS = 5;

    private final long epochMillis;
    private final long machineId;
    private final LongSupplier clock;

    private long lastTimestamp = -1L;
    private long sequence = 0L;

    public SnowflakeIdGenerator(long machineId, Instant epoch) {
        this(machineId, epoch, System::currentTimeMillis);
    }

    SnowflakeIdGenerator(long machineId, Instant epoch, LongSupplier clock) {
        if (machineId < 0 || machineId > MAX_MACHINE_ID) {
            throw new IllegalArgumentException("machineId must be between 0 and " + MAX_MACHINE_ID + " but was " + machineId);
        }
        this.machineId = machineId;
        this.epochMillis = epoch.toEpochMilli();
        this.clock = clock;
        if (currentTimestamp() < 0) {
            throw new IllegalArgumentException("Snowflake epoch " + epoch + " is in the future");
        }
    }

    public synchronized long nextId() {
        long now = currentTimestamp();

        if (now < lastTimestamp) {
            long drift = lastTimestamp - now;
            if (drift > MAX_BACKWARDS_DRIFT_MS) {
                throw new IllegalStateException("Clock moved backwards by " + drift + " ms; refusing to generate IDs");
            }
            now = waitUntil(lastTimestamp);
        }

        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                // 4096 IDs already issued in this millisecond: wait for the next one.
                now = waitUntil(lastTimestamp + 1);
            }
        } else {
            sequence = 0;
        }

        if (now > MAX_TIMESTAMP) {
            throw new IllegalStateException("Timestamp overflow: the 41-bit range after the epoch is exhausted");
        }

        lastTimestamp = now;
        return (now << TIMESTAMP_SHIFT) | (machineId << MACHINE_ID_SHIFT) | sequence;
    }

    /** Splits an ID back into its components. Handy for debugging and tests. */
    public Parts parse(long id) {
        long timestamp = (id >>> TIMESTAMP_SHIFT) & MAX_TIMESTAMP;
        long machine = (id >>> MACHINE_ID_SHIFT) & MAX_MACHINE_ID;
        long seq = id & MAX_SEQUENCE;
        return new Parts(Instant.ofEpochMilli(epochMillis + timestamp), machine, seq);
    }

    public long machineId() {
        return machineId;
    }

    private long currentTimestamp() {
        return clock.getAsLong() - epochMillis;
    }

    private long waitUntil(long target) {
        long now = currentTimestamp();
        while (now < target) {
            Thread.onSpinWait();
            now = currentTimestamp();
        }
        return now;
    }

    public record Parts(Instant timestamp, long machineId, long sequence) {
    }
}
