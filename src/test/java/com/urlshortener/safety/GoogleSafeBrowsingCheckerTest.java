package com.urlshortener.safety;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GoogleSafeBrowsingCheckerTest {

    private MockRestServiceServer server;
    private GoogleSafeBrowsingChecker checker;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://safebrowsing.test");
        server = MockRestServiceServer.bindTo(builder).build();
        checker = new GoogleSafeBrowsingChecker(builder.build(), "test-api-key");
    }

    @Test
    void sendsTheV4RequestWithTheKeyInAHeader() {
        server.expect(requestTo("https://safebrowsing.test/v4/threatMatches:find"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Goog-Api-Key", "test-api-key"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.client.clientId").value("url-shortener"))
                .andExpect(jsonPath("$.threatInfo.threatTypes.length()").value(4))
                .andExpect(jsonPath("$.threatInfo.platformTypes[0]").value("ANY_PLATFORM"))
                .andExpect(jsonPath("$.threatInfo.threatEntryTypes[0]").value("URL"))
                .andExpect(jsonPath("$.threatInfo.threatEntries[0].url").value("https://example.com/"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        Map<String, String> threats = checker.findThreats(List.of("https://example.com/"));

        assertThat(threats).isEmpty(); // Google answers {} when nothing matches
        server.verify();
    }

    @Test
    void parsesMatches() {
        server.expect(requestTo("https://safebrowsing.test/v4/threatMatches:find"))
                .andRespond(withSuccess("""
                        {"matches": [
                          {"threatType": "SOCIAL_ENGINEERING", "platformType": "ANY_PLATFORM",
                           "threat": {"url": "http://phish.example/login"}, "cacheDuration": "300s",
                           "threatEntryType": "URL"}
                        ]}
                        """, MediaType.APPLICATION_JSON));

        Map<String, String> threats = checker.findThreats(List.of("http://phish.example/login", "https://ok.example"));

        assertThat(threats).containsExactly(Map.entry("http://phish.example/login", "SOCIAL_ENGINEERING"));
    }

    @Test
    void errorsBecomeUnavailableWithoutLeakingTheKey() {
        server.expect(requestTo("https://safebrowsing.test/v4/threatMatches:find"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> checker.findThreats(List.of("https://example.com")))
                .isInstanceOf(SafetyCheckUnavailableException.class)
                .hasMessageContaining("503")
                .hasMessageNotContaining("test-api-key");
    }
}
