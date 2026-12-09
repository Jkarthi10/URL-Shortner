package com.urlshortener.analytics;

import com.jayway.jsonpath.JsonPath;
import com.urlshortener.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** End to end: redirect -> Kafka -> consumer -> PostgreSQL -> stats API, against a real Kafka broker. */
class ClickAnalyticsIntegrationTest extends AbstractIntegrationTest {

    private static final String BROWSER = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 Safari/605.1.15";

    @Test
    void clicksFlowThroughKafkaIntoTheOwnersStats() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/launch\", \"customAlias\": \"launch-day\"}", alice.auth());

        for (int i = 0; i < 3; i++) {
            mockMvc.perform(get("/" + code).header("User-Agent", BROWSER)).andExpect(status().isFound());
        }
        mockMvc.perform(head("/" + code).header("User-Agent", BROWSER));                                  // not a click
        mockMvc.perform(get("/" + code).header("User-Agent", "Slackbot-LinkExpanding 1.0")).andExpect(status().isFound()); // a preview

        long total = awaitTotalClicks(alice, code, 3);
        assertThat(total).isEqualTo(3);

        String today = LocalDate.now(ZoneOffset.UTC).toString();
        mockMvc.perform(get("/api/v1/me/urls/" + code + "/stats").with(alice.cookieOnly()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shortCode").value(code))
                .andExpect(jsonPath("$.days.length()").value(30))
                .andExpect(jsonPath("$.days[29].day").value(today))
                .andExpect(jsonPath("$.days[29].clicks").value(3))
                .andExpect(jsonPath("$.days[0].clicks").value(0));

        mockMvc.perform(get("/api/v1/me/urls").with(alice.cookieOnly()))
                .andExpect(jsonPath("$.items[0].clicks").value(3));
        // Click counts are private to the owner: the public details endpoint doesn't show them.
        mockMvc.perform(get("/api/v1/urls/" + code))
                .andExpect(jsonPath("$.clicks").doesNotExist());
    }

    @Test
    void statsAreOnlyForTheOwnerOrAnAdmin() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/private\"}", alice.auth());
        BrowserSession bob = signUp("bob@example.com");
        BrowserSession admin = signUp(ADMIN_EMAIL);

        mockMvc.perform(get("/api/v1/me/urls/" + code + "/stats").with(bob.cookieOnly())).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/me/urls/" + code + "/stats")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/me/urls/" + code + "/stats?days=7").with(admin.cookieOnly()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days.length()").value(7))
                .andExpect(jsonPath("$.totalClicks").value(0));
        mockMvc.perform(get("/api/v1/me/urls/does-not-exist/stats").with(alice.cookieOnly()))
                .andExpect(status().isNotFound());
    }

    /** Polls the stats endpoint until the expected count arrives (Kafka is asynchronous) or 30 s pass. */
    private long awaitTotalClicks(BrowserSession session, String code, long expected) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        long total = -1;
        while (System.currentTimeMillis() < deadline) {
            String body = mockMvc.perform(get("/api/v1/me/urls/" + code + "/stats").with(session.cookieOnly())
                            .accept(MediaType.APPLICATION_JSON))
                    .andReturn().getResponse().getContentAsString();
            total = ((Number) JsonPath.read(body, "$.totalClicks")).longValue();
            if (total >= expected) {
                Thread.sleep(1500); // give stray duplicates a chance to show up before asserting
                body = mockMvc.perform(get("/api/v1/me/urls/" + code + "/stats").with(session.cookieOnly()))
                        .andReturn().getResponse().getContentAsString();
                return ((Number) JsonPath.read(body, "$.totalClicks")).longValue();
            }
            Thread.sleep(250);
        }
        return total;
    }
}
