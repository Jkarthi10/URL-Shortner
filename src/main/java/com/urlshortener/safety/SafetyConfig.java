package com.urlshortener.safety;

import com.urlshortener.config.SafetyProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;

@Configuration(proxyBeanMethods = false)
public class SafetyConfig {

    private static final Logger log = LoggerFactory.getLogger(SafetyConfig.class);

    @Bean
    UrlSafetyChecker urlSafetyChecker(SafetyProperties properties) {
        if (!properties.googleEnabled()) {
            log.warn("Google Safe Browsing is OFF (app.safety.google-api-key is not set). "
                    + "Only the domain blocklist protects against malicious links.");
            return new DisabledChecker();
        }
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        RestClient client = RestClient.builder()
                .baseUrl(properties.googleApiUrl())
                .requestFactory(requestFactory)
                .build();
        return new GoogleSafeBrowsingChecker(client, properties.googleApiKey());
    }

    static final class DisabledChecker implements UrlSafetyChecker {

        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public Map<String, String> findThreats(Collection<String> urls) {
            return Map.of();
        }
    }
}
