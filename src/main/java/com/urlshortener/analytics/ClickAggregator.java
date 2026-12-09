package com.urlshortener.analytics;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * Turns a batch of click events into per-link daily counts in PostgreSQL, exactly once.
 *
 * <p>Kafka delivers <em>at least</em> once: after a crash or rebalance, records whose offsets were not yet
 * committed to Kafka arrive again. To avoid counting them twice, the next offset to count for each partition
 * is stored in PostgreSQL and updated <b>in the same transaction</b> as the counts. A redelivered record has
 * an offset below the stored one and is skipped. Either both the counts and the offsets are saved, or
 * neither is.
 *
 * <p>One trap: if the topic is deleted and recreated, offsets start again at 0 and every new record would
 * look like a duplicate forever. A stored offset can only be higher than the partition's end offset if that
 * happened, so in that case the bookkeeping is reset instead.
 */
@Component
public class ClickAggregator {

    private static final Logger log = LoggerFactory.getLogger(ClickAggregator.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public ClickAggregator(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    /**
     * @param counted      clicks added to the stats
     * @param duplicates   records skipped because they were already counted
     * @param malformed    records that weren't valid click events
     * @param unknownLinks clicks for links that no longer exist
     */
    public record Result(int counted, int duplicates, int malformed, int unknownLinks) {
    }

    private record DayKey(String code, LocalDate day) {
    }

    /**
     * @param endOffset the partition's current end offset, asked only when a record looks like a duplicate
     */
    @Transactional
    public Result apply(List<ConsumerRecord<String, String>> records, ToLongFunction<TopicPartition> endOffset) {
        if (records.isEmpty()) {
            return new Result(0, 0, 0, 0);
        }

        // 1. Lock each partition's bookkeeping row, so two consumers (e.g. during a rebalance) can't both count.
        Map<TopicPartition, Long> nextOffset = new HashMap<>();
        for (ConsumerRecord<String, String> record : records) {
            TopicPartition partition = new TopicPartition(record.topic(), record.partition());
            nextOffset.computeIfAbsent(partition, this::lockNextOffset);
        }
        Map<TopicPartition, Long> startOffset = new HashMap<>(nextOffset);

        // 2. Skip what was already counted, parse the rest, and add up clicks per link per day.
        Map<DayKey, Long> counts = new HashMap<>();
        int duplicates = 0;
        int malformed = 0;
        for (ConsumerRecord<String, String> record : records) {
            TopicPartition partition = new TopicPartition(record.topic(), record.partition());
            long start = startOffset.get(partition);
            if (record.offset() < start) {
                if (start > endOffset.applyAsLong(partition)) {
                    log.warn("Topic {} appears to have been recreated (stored offset {} is past its end); resetting",
                            partition, start);
                    startOffset.put(partition, record.offset());
                    nextOffset.put(partition, record.offset());
                } else {
                    duplicates++;
                    continue;
                }
            }
            nextOffset.merge(partition, record.offset() + 1, Math::max);

            ClickEvent event = parse(record.value());
            if (event == null || event.code() == null || event.code().isBlank()) {
                malformed++;
                continue;
            }
            LocalDate day = Instant.ofEpochMilli(event.at()).atZone(ZoneOffset.UTC).toLocalDate();
            counts.merge(new DayKey(event.code(), day), 1L, Long::sum);
        }

        // 3. Resolve short codes to link ids (one query per batch); drop clicks for deleted links.
        Map<String, Long> ids = linkIds(counts.keySet().stream().map(DayKey::code).distinct().toList());
        List<Object[]> upserts = new ArrayList<>();
        int counted = 0;
        int unknown = 0;
        for (Map.Entry<DayKey, Long> entry : counts.entrySet()) {
            Long id = ids.get(entry.getKey().code());
            if (id == null) {
                unknown += entry.getValue().intValue();
                continue;
            }
            upserts.add(new Object[]{id, Date.valueOf(entry.getKey().day()), entry.getValue()});
            counted += entry.getValue().intValue();
        }

        // 4. Add the counts and move the bookkeeping forward, in this same transaction.
        if (!upserts.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO link_clicks_daily (url_id, day, clicks) VALUES (?, ?, ?)
                    ON CONFLICT (url_id, day) DO UPDATE SET clicks = link_clicks_daily.clicks + EXCLUDED.clicks
                    """, upserts);
        }
        nextOffset.forEach((partition, offset) -> jdbc.update(
                "UPDATE click_consumer_offsets SET next_offset = ? WHERE topic = ? AND partition_id = ?",
                offset, partition.topic(), partition.partition()));

        return new Result(counted, duplicates, malformed, unknown);
    }

    private long lockNextOffset(TopicPartition partition) {
        jdbc.update("""
                INSERT INTO click_consumer_offsets (topic, partition_id, next_offset) VALUES (?, ?, 0)
                ON CONFLICT DO NOTHING
                """, partition.topic(), partition.partition());
        Long offset = jdbc.queryForObject(
                "SELECT next_offset FROM click_consumer_offsets WHERE topic = ? AND partition_id = ? FOR UPDATE",
                Long.class, partition.topic(), partition.partition());
        return offset == null ? 0 : offset;
    }

    private Map<String, Long> linkIds(List<String> codes) {
        Map<String, Long> ids = new HashMap<>();
        if (codes.isEmpty()) {
            return ids;
        }
        named.query("SELECT id, short_code FROM short_urls WHERE short_code IN (:codes)",
                Map.of("codes", codes),
                row -> {
                    ids.put(row.getString("short_code"), row.getLong("id"));
                });
        return ids;
    }

    private static ClickEvent parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.readValue(value, ClickEvent.class);
        } catch (JacksonException e) {
            return null;
        }
    }
}
