package com.urlshortener.analytics;

import com.urlshortener.AbstractIntegrationTest;
import com.urlshortener.url.RedirectType;
import com.urlshortener.url.ShortUrl;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The exactly-once counting logic, fed hand-made Kafka records (on a topic name of its own, so the live
 * consumer's bookkeeping is untouched).
 */
class ClickAggregatorIntegrationTest extends AbstractIntegrationTest {

    private static final long DEC_8 = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli();
    private static final long DEC_9 = Instant.parse("2026-12-09T23:59:00Z").toEpochMilli();

    @Autowired
    private ClickAggregator aggregator;

    @Autowired
    private JdbcTemplate jdbc;

    private String topic;
    private ShortUrl promo;
    private ShortUrl docs;

    @BeforeEach
    void links() {
        topic = "test-clicks-" + UUID.randomUUID();
        promo = repository.save(new ShortUrl(1001L, "promo", "https://example.com/promo", true, RedirectType.TEMPORARY, Instant.now(), null));
        docs = repository.save(new ShortUrl(1002L, "docs", "https://example.com/docs", true, RedirectType.TEMPORARY, Instant.now(), null));
    }

    private ConsumerRecord<String, String> click(int partition, long offset, String code, long at) {
        return new ConsumerRecord<>(topic, partition, offset, code, "{\"code\":\"" + code + "\",\"at\":" + at + "}");
    }

    private long clicks(ShortUrl url, String day) {
        Long count = jdbc.query("SELECT clicks FROM link_clicks_daily WHERE url_id = ? AND day = ?::date",
                rs -> rs.next() ? rs.getLong(1) : 0L, url.getId(), day);
        return count == null ? 0 : count;
    }

    @Test
    void countsClicksPerLinkPerUtcDay() {
        ClickAggregator.Result result = aggregator.apply(List.of(
                click(0, 0, "promo", DEC_8),
                click(0, 1, "promo", DEC_8),
                click(0, 2, "promo", DEC_9),
                click(1, 0, "docs", DEC_9)), partition -> 100);

        assertThat(result).isEqualTo(new ClickAggregator.Result(4, 0, 0, 0));
        assertThat(clicks(promo, "2026-12-08")).isEqualTo(2);
        assertThat(clicks(promo, "2026-12-09")).isEqualTo(1);
        assertThat(clicks(docs, "2026-12-09")).isEqualTo(1);
    }

    @Test
    void aRedeliveredBatchIsNotCountedTwice() {
        List<ConsumerRecord<String, String>> batch = List.of(click(0, 0, "promo", DEC_8), click(0, 1, "promo", DEC_8));
        aggregator.apply(batch, partition -> 2);

        // Kafka delivers the same records again (e.g. the app crashed before committing to Kafka) plus one new one.
        ClickAggregator.Result again = aggregator.apply(
                List.of(click(0, 0, "promo", DEC_8), click(0, 1, "promo", DEC_8), click(0, 2, "promo", DEC_8)),
                partition -> 3);

        assertThat(again).isEqualTo(new ClickAggregator.Result(1, 2, 0, 0));
        assertThat(clicks(promo, "2026-12-08")).isEqualTo(3);
    }

    @Test
    void partitionsAreTrackedSeparately() {
        aggregator.apply(List.of(click(0, 0, "promo", DEC_8), click(0, 1, "promo", DEC_8)), partition -> 2);

        // Offset 0 on partition 1 is new, even though offset 0 on partition 0 was already counted.
        ClickAggregator.Result result = aggregator.apply(List.of(click(1, 0, "promo", DEC_8)), partition -> 1);

        assertThat(result.counted()).isEqualTo(1);
        assertThat(clicks(promo, "2026-12-08")).isEqualTo(3);
    }

    @Test
    void recoversWhenTheTopicWasRecreated() {
        aggregator.apply(List.of(click(0, 0, "promo", DEC_8), click(0, 1, "promo", DEC_8), click(0, 2, "promo", DEC_8)),
                partition -> 3);

        // The topic was deleted and created again: offsets restart at 0, and the partition now ends at 1.
        ClickAggregator.Result result = aggregator.apply(List.of(click(0, 0, "promo", DEC_9)), partition -> 1);

        assertThat(result).isEqualTo(new ClickAggregator.Result(1, 0, 0, 0));
        assertThat(clicks(promo, "2026-12-09")).isEqualTo(1);
    }

    @Test
    void skipsMalformedEventsAndClicksForDeletedLinks() {
        ClickAggregator.Result result = aggregator.apply(List.of(
                new ConsumerRecord<>(topic, 0, 0, "x", "not json"),
                new ConsumerRecord<>(topic, 0, 1, "x", "{\"at\":1}"),
                click(0, 2, "no-such-link", DEC_8),
                click(0, 3, "docs", DEC_8)), partition -> 4);

        assertThat(result).isEqualTo(new ClickAggregator.Result(1, 0, 2, 1));
        assertThat(clicks(docs, "2026-12-08")).isEqualTo(1);
    }

    @Test
    void deletingALinkDeletesItsStats() {
        aggregator.apply(List.of(click(0, 0, "promo", DEC_8)), partition -> 1);
        assertThat(clicks(promo, "2026-12-08")).isEqualTo(1);

        repository.delete(promo);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM link_clicks_daily WHERE url_id = ?", Long.class, promo.getId()))
                .isZero();
    }
}
