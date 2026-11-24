package com.urlshortener;

import com.urlshortener.safety.SafetyCheckUnavailableException;
import com.urlshortener.safety.UrlSafetyChecker;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Stands in for Google Safe Browsing in integration tests: tests decide which URLs are "malicious". */
public class FakeSafetyChecker implements UrlSafetyChecker {

    private final Map<String, String> threats = new ConcurrentHashMap<>();
    private volatile boolean available = true;

    public void flag(String url, String threatType) {
        threats.put(url, threatType);
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    public void reset() {
        threats.clear();
        available = true;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public Map<String, String> findThreats(Collection<String> urls) {
        if (!available) {
            throw new SafetyCheckUnavailableException("fake provider is down");
        }
        Map<String, String> found = new HashMap<>();
        for (String url : urls) {
            String threat = threats.get(url);
            if (threat != null) {
                found.put(url, threat);
            }
        }
        return found;
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {

        @Bean
        @Primary
        FakeSafetyChecker fakeSafetyChecker() {
            return new FakeSafetyChecker();
        }
    }
}
