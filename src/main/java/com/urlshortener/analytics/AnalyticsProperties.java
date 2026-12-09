package com.urlshortener.analytics;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param enabled       publish click events and run the consumer
 * @param topic         Kafka topic for click events
 * @param partitions    partitions of the topic when it is created (events are keyed by short code, so
 *                      one link's clicks stay in order on one partition)
 * @param queueCapacity clicks waiting to be sent; beyond this they are dropped rather than slowing redirects
 */
@Validated
@ConfigurationProperties(prefix = "app.analytics")
public record AnalyticsProperties(
        boolean enabled,
        @NotBlank String topic,
        @Positive int partitions,
        @Positive int queueCapacity) {
}
