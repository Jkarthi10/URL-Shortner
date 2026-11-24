package com.urlshortener.safety;

import com.urlshortener.config.SafetyProperties;
import com.urlshortener.url.InvalidUrlRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UrlSafetyServiceTest {

    private static SafetyProperties properties() {
        return new SafetyProperties(null, "https://safebrowsing.test", List.of("bit.ly", "TinyURL.com"),
                new SafetyProperties.Rescan(false, "-", 500, Duration.ofDays(7)));
    }

    private static UrlSafetyChecker checker(Map<String, String> threats, boolean available) {
        return new UrlSafetyChecker() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public Map<String, String> findThreats(Collection<String> urls) {
                if (!available) {
                    throw new SafetyCheckUnavailableException("down");
                }
                return threats;
            }
        };
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://bit.ly/abc", "http://BIT.LY/x", "https://www.bit.ly/y", "https://tinyurl.com/z"})
    void blocksOtherShortenersAndTheirSubdomains(String url) {
        UrlSafetyService service = new UrlSafetyService(checker(Map.of(), true), properties());

        assertThatThrownBy(() -> service.assertAllowed(url))
                .isInstanceOf(InvalidUrlRequestException.class)
                .hasMessageContaining("shorteners");
    }

    @Test
    void doesNotBlockLookalikeDomains() {
        UrlSafetyService service = new UrlSafetyService(checker(Map.of(), true), properties());

        assertThat(service.assertAllowed("https://notbit.ly/page")).isEqualTo(UrlSafetyService.Outcome.CHECKED_SAFE);
        assertThat(service.assertAllowed("https://bit.ly.example.com/page")).isEqualTo(UrlSafetyService.Outcome.CHECKED_SAFE);
    }

    @Test
    void rejectsUrlsFlaggedBySafeBrowsing() {
        String url = "http://phish.example/login";
        UrlSafetyService service = new UrlSafetyService(checker(Map.of(url, "SOCIAL_ENGINEERING"), true), properties());

        assertThatThrownBy(() -> service.assertAllowed(url))
                .isInstanceOf(InvalidUrlRequestException.class)
                .hasMessageContaining("phishing");
    }

    @Test
    void acceptsButMarksUncheckedWhenTheProviderIsDown() {
        UrlSafetyService service = new UrlSafetyService(checker(Map.of(), false), properties());

        assertThat(service.assertAllowed("https://example.com")).isEqualTo(UrlSafetyService.Outcome.NOT_CHECKED);
    }
}
