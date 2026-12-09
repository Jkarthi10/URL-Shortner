package com.urlshortener.analytics;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads the counts that {@link ClickAggregator} writes. */
@Service
public class ClickStatsService {

    public static final int MAX_DAYS = 90;

    private final NamedParameterJdbcTemplate named;

    public ClickStatsService(NamedParameterJdbcTemplate named) {
        this.named = named;
    }

    public record DayCount(LocalDate day, long clicks) {
    }

    /** All-time clicks for each link (links with no clicks are absent from the map). */
    public Map<Long, Long> totals(Collection<Long> urlIds) {
        Map<Long, Long> totals = new HashMap<>();
        if (urlIds.isEmpty()) {
            return totals;
        }
        named.query("SELECT url_id, SUM(clicks) AS total FROM link_clicks_daily WHERE url_id IN (:ids) GROUP BY url_id",
                Map.of("ids", urlIds),
                row -> {
                    totals.put(row.getLong("url_id"), row.getLong("total"));
                });
        return totals;
    }

    /** One entry per day for the last {@code days} days up to {@code today} (UTC), oldest first, zeros included. */
    public List<DayCount> daily(long urlId, int days, LocalDate today) {
        int span = Math.clamp(days, 1, MAX_DAYS);
        LocalDate from = today.minusDays(span - 1L);
        Map<LocalDate, Long> byDay = new HashMap<>();
        named.query("SELECT day, clicks FROM link_clicks_daily WHERE url_id = :id AND day BETWEEN :from AND :to",
                Map.of("id", urlId, "from", java.sql.Date.valueOf(from), "to", java.sql.Date.valueOf(today)),
                row -> {
                    byDay.put(row.getDate("day").toLocalDate(), row.getLong("clicks"));
                });
        List<DayCount> series = new ArrayList<>(span);
        for (LocalDate day = from; !day.isAfter(today); day = day.plusDays(1)) {
            series.add(new DayCount(day, byDay.getOrDefault(day, 0L)));
        }
        return series;
    }
}
