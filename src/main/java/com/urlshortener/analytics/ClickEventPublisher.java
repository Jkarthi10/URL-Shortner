package com.urlshortener.analytics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Sends a click event to Kafka for every redirect, without ever slowing the redirect down.
 *
 * <p>The request thread only drops the event into a bounded in-memory queue and returns. One background
 * thread sends queued events to Kafka. If Kafka is slow or down, the queue fills and further clicks are
 * dropped (and counted): analytics are best-effort, redirects are not.
 *
 * <p>Not counted: HEAD requests, and bots or link-preview fetchers (Slack, WhatsApp, search crawlers),
 * which would otherwise inflate a link's numbers every time someone pastes it into a chat.
 */
@Component
public class ClickEventPublisher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ClickEventPublisher.class);
    static final Pattern BOT = Pattern.compile(
            "bot|crawl|spider|slurp|facebookexternalhit|embedly|whatsapp|skypeuripreview|preview",
            Pattern.CASE_INSENSITIVE);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final KafkaTemplate<String, String> kafka;
    private final AnalyticsProperties properties;
    private final Clock clock;
    private final ThreadPoolExecutor sender;
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    public ClickEventPublisher(KafkaTemplate<String, String> kafka, AnalyticsProperties properties, Clock clock) {
        this.kafka = kafka;
        this.properties = properties;
        this.clock = clock;
        this.sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(properties.queueCapacity()),
                runnable -> {
                    Thread thread = new Thread(runnable, "click-publisher");
                    thread.setDaemon(true);
                    return thread;
                },
                (runnable, executor) -> onDropped());
    }

    /** Called on the redirect path: never blocks and never throws. */
    public void recordClick(String shortCode, String httpMethod, String userAgent) {
        if (!properties.enabled() || !"GET".equals(httpMethod) || isBot(userAgent)) {
            return;
        }
        ClickEvent event = new ClickEvent(shortCode, clock.millis());
        try {
            sender.execute(() -> send(event));
        } catch (RuntimeException e) {
            onDropped();
        }
    }

    static boolean isBot(String userAgent) {
        return userAgent != null && BOT.matcher(userAgent).find();
    }

    private void send(ClickEvent event) {
        try {
            // Keyed by short code: all clicks for one link land on the same partition, in order.
            kafka.send(properties.topic(), event.code(), JSON.writeValueAsString(event))
                    .whenComplete((result, error) -> {
                        if (error != null) {
                            onFailed(error);
                        }
                    });
        } catch (RuntimeException e) {
            onFailed(e);
        }
    }

    private void onDropped() {
        long count = dropped.incrementAndGet();
        if (Long.bitCount(count) == 1) { // log at 1, 2, 4, 8, ... so an outage can't flood the logs
            log.warn("Click queue full: {} click event(s) dropped so far (is Kafka reachable?)", count);
        }
    }

    private void onFailed(Throwable error) {
        long count = failed.incrementAndGet();
        if (Long.bitCount(count) == 1) {
            log.warn("Could not send click event to Kafka ({} failure(s) so far): {}", count, error.getMessage());
        }
    }

    long droppedCount() {
        return dropped.get();
    }

    long failedCount() {
        return failed.get();
    }

    @Override
    public void destroy() throws InterruptedException {
        sender.shutdown(); // send what's queued, then stop
        sender.awaitTermination(5, TimeUnit.SECONDS);
    }
}
