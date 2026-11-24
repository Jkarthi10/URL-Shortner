package com.urlshortener.safety;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Google Safe Browsing Lookup API v4 ({@code POST /v4/threatMatches:find}).
 *
 * <p>The API key goes in the {@code X-Goog-Api-Key} header rather than the query string, so it can't leak
 * into error messages or logs that include the request URL. Note: the free Safe Browsing API is for
 * non-commercial use; a commercial service would use Google's Web Risk API (same idea, different terms).
 */
public class GoogleSafeBrowsingChecker implements UrlSafetyChecker {

    static final int MAX_URLS_PER_REQUEST = 500;
    static final List<String> THREAT_TYPES =
            List.of("MALWARE", "SOCIAL_ENGINEERING", "UNWANTED_SOFTWARE", "POTENTIALLY_HARMFUL_APPLICATION");

    private final RestClient client;
    private final String apiKey;

    public GoogleSafeBrowsingChecker(RestClient client, String apiKey) {
        this.client = client;
        this.apiKey = apiKey;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public Map<String, String> findThreats(Collection<String> urls) {
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(urls));
        Map<String, String> threats = new HashMap<>();
        for (int from = 0; from < unique.size(); from += MAX_URLS_PER_REQUEST) {
            List<String> batch = unique.subList(from, Math.min(from + MAX_URLS_PER_REQUEST, unique.size()));
            FindResponse response = call(batch);
            if (response != null && response.matches() != null) {
                for (Match match : response.matches()) {
                    if (match.threat() != null && match.threat().url() != null) {
                        threats.putIfAbsent(match.threat().url(), match.threatType());
                    }
                }
            }
        }
        return threats;
    }

    private FindResponse call(List<String> urls) {
        FindRequest request = new FindRequest(
                new ClientInfo("url-shortener", "1.0"),
                new ThreatInfo(THREAT_TYPES, List.of("ANY_PLATFORM"), List.of("URL"),
                        urls.stream().map(ThreatEntry::new).toList()));
        try {
            return client.post()
                    .uri("/v4/threatMatches:find")
                    .header("X-Goog-Api-Key", apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(FindResponse.class);
        } catch (RestClientResponseException e) {
            throw new SafetyCheckUnavailableException("Safe Browsing answered HTTP " + e.getStatusCode().value());
        } catch (RestClientException e) {
            throw new SafetyCheckUnavailableException("Safe Browsing unreachable: " + e.getClass().getSimpleName());
        }
    }

    record FindRequest(ClientInfo client, ThreatInfo threatInfo) {
    }

    record ClientInfo(String clientId, String clientVersion) {
    }

    record ThreatInfo(List<String> threatTypes, List<String> platformTypes, List<String> threatEntryTypes,
                      List<ThreatEntry> threatEntries) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ThreatEntry(String url) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Match(String threatType, ThreatEntry threat) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record FindResponse(List<Match> matches) {
    }
}
