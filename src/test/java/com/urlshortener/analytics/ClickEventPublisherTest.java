package com.urlshortener.analytics;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClickEventPublisherTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);
    private static final String BROWSER = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36";

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private ClickEventPublisher publisher;

    private ClickEventPublisher publisher(boolean enabled, int queueCapacity) {
        publisher = new ClickEventPublisher(kafka, new AnalyticsProperties(enabled, "clicks", 3, queueCapacity), CLOCK);
        return publisher;
    }

    @AfterEach
    void stop() throws InterruptedException {
        if (publisher != null) {
            publisher.destroy();
        }
    }

    @Test
    void sendsAClickKeyedByShortCode() {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(new CompletableFuture<>());

        publisher(true, 100).recordClick("abc123", "GET", BROWSER);

        verify(kafka, timeout(2000)).send("clicks", "abc123", "{\"code\":\"abc123\",\"at\":" + CLOCK.millis() + "}");
    }

    @Test
    void ignoresHeadRequestsAndDisabledAnalytics() {
        publisher(true, 100).recordClick("abc123", "HEAD", BROWSER);
        verify(kafka, after(300).never()).send(anyString(), anyString(), anyString());

        stopQuietly();
        publisher(false, 100).recordClick("abc123", "GET", BROWSER);
        verify(kafka, after(300).never()).send(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
            "Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)",
            "WhatsApp/2.23.20.0",
            "facebookexternalhit/1.1",
            "Mozilla/5.0 (compatible; Discordbot/2.0)"
    })
    void botsAndLinkPreviewsAreNotCounted(String userAgent) {
        assertThat(ClickEventPublisher.isBot(userAgent)).isTrue();
    }

    @Test
    void realBrowsersAndMissingUserAgentsAreCounted() {
        assertThat(ClickEventPublisher.isBot(BROWSER)).isFalse();
        assertThat(ClickEventPublisher.isBot(null)).isFalse();
    }

    @Test
    void kafkaErrorsNeverReachTheRedirect() {
        when(kafka.send(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("broker down"));

        ClickEventPublisher p = publisher(true, 100);
        assertThatNoException().isThrownBy(() -> p.recordClick("abc123", "GET", BROWSER));

        verify(kafka, timeout(2000)).send(eq("clicks"), eq("abc123"), anyString());
        waitUntil(() -> p.failedCount() == 1);
        assertThat(p.failedCount()).isEqualTo(1);
    }

    @Test
    void dropsClicksInsteadOfBlockingWhenTheQueueIsFull() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS); // Kafka is "stuck"
            return CompletableFuture.<SendResult<String, String>>completedFuture(null);
        });
        ClickEventPublisher p = publisher(true, 2);

        long start = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            p.recordClick("code" + i, "GET", BROWSER); // 1 in flight, 2 queued, 7 dropped
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        release.countDown();

        assertThat(elapsedMillis).isLessThan(500); // the caller never waited on Kafka
        assertThat(p.droppedCount()).isBetween(6L, 8L);
    }

    private void stopQuietly() {
        try {
            publisher.destroy();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        publisher = null;
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 2000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
    }
}
