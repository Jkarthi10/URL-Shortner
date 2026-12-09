package com.urlshortener.analytics;

/**
 * One click, as sent through Kafka. Deliberately minimal: no IP address and no user agent are stored,
 * so the analytics hold no personal data.
 *
 * @param code the short code that was followed
 * @param at   when, in epoch milliseconds (UTC)
 */
public record ClickEvent(String code, long at) {
}
