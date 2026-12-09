package com.urlshortener.analytics;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads click events in batches (up to 500 at a time) and hands each batch to {@link ClickAggregator}.
 * Spring Kafka commits the batch's offsets to Kafka only after this method returns successfully; if it
 * throws, the batch is retried, and the aggregator's own offset bookkeeping keeps retries from double counting.
 */
@Component
@ConditionalOnProperty(prefix = "app.analytics", name = "enabled", havingValue = "true")
class ClickConsumer {

    private static final Logger log = LoggerFactory.getLogger(ClickConsumer.class);

    private final ClickAggregator aggregator;

    ClickConsumer(ClickAggregator aggregator) {
        this.aggregator = aggregator;
    }

    @KafkaListener(id = "click-aggregator", topics = "${app.analytics.topic}", groupId = "click-aggregator", batch = "true")
    void onClicks(List<ConsumerRecord<String, String>> records, Consumer<?, ?> consumer) {
        Map<TopicPartition, Long> endOffsets = new HashMap<>();
        ClickAggregator.Result result = aggregator.apply(records, partition -> endOffsets.computeIfAbsent(partition,
                p -> consumer.endOffsets(Set.of(p)).getOrDefault(p, 0L)));
        if (result.duplicates() > 0 || result.malformed() > 0) {
            log.info("Click batch: {} counted, {} already counted, {} malformed, {} for deleted links",
                    result.counted(), result.duplicates(), result.malformed(), result.unknownLinks());
        }
    }
}
