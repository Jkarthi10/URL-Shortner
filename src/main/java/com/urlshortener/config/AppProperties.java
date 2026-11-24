package com.urlshortener.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** Strongly-typed application settings bound from the {@code app.*} namespace. */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @NotBlank String baseUrl,
        @Valid @NotNull Snowflake snowflake,
        @Valid @NotNull Cache cache,
        @Valid @NotNull RateLimit rateLimit,
        @Valid @NotNull Cleanup cleanup) {

    /**
     * @param machineId unique per running instance (0-1023); set via APP_SNOWFLAKE_MACHINE_ID
     * @param epoch     custom epoch; IDs count milliseconds from here, so a recent epoch keeps codes short
     */
    public record Snowflake(@Min(0) @Max(1023) long machineId, @NotNull Instant epoch) {
    }

    /**
     * @param ttl         how long a resolved link stays in Redis (jittered by +/-10% to avoid synchronized expiry)
     * @param negativeTtl how long an unknown code is remembered as "not found" (protects PostgreSQL from repeated misses)
     */
    public record Cache(@NotNull Duration ttl, @NotNull Duration negativeTtl) {
    }

    /** Named token buckets, referenced from controllers via {@code @RateLimited("name")}. */
    public record RateLimit(boolean enabled, @NotNull Map<String, @Valid Bucket> buckets) {
    }

    /**
     * @param capacity        maximum burst size
     * @param refillPerSecond sustained rate (tokens added per second)
     */
    public record Bucket(@Positive long capacity, @Positive double refillPerSecond) {
    }

    /**
     * @param enabled     whether the scheduled purge of long-expired links runs
     * @param gracePeriod expired links are kept this long (still answering 410 Gone) before being deleted
     * @param batchSize   rows deleted per transaction, so a big backlog never becomes one huge, lock-heavy DELETE
     */
    public record Cleanup(boolean enabled, @NotNull Duration gracePeriod, @Positive int batchSize) {
    }
}
