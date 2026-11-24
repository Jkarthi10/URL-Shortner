package com.urlshortener.url;

import com.urlshortener.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** "My links": listing, editing and deleting your own links, and only your own. */
class OwnershipIntegrationTest extends AbstractIntegrationTest {

    @Test
    void myLinksListsOnlyMyLinksNewestFirst() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        BrowserSession bob = signUp("bob@example.com");
        String first = createShortUrl("{\"longUrl\": \"https://example.com/1\"}", alice.auth());
        String second = createShortUrl("{\"longUrl\": \"https://example.com/2\"}", alice.auth());
        createShortUrl("{\"longUrl\": \"https://example.com/bob\"}", bob.auth());
        createShortUrl("{\"longUrl\": \"https://example.com/anon\"}");

        mockMvc.perform(get("/api/v1/me/urls").with(alice.cookieOnly()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].shortCode").value(second))
                .andExpect(jsonPath("$.items[1].shortCode").value(first))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void myLinksIsPaginated() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        for (int i = 0; i < 3; i++) {
            createShortUrl("{\"longUrl\": \"https://example.com/p" + i + "\"}", alice.auth());
        }

        mockMvc.perform(get("/api/v1/me/urls?page=0&size=2").with(alice.cookieOnly()))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));
        mockMvc.perform(get("/api/v1/me/urls?page=1&size=2").with(alice.cookieOnly()))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void ownerCanDeleteAndTheRedirectStopsImmediately() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/delete-me\"}", alice.auth());
        mockMvc.perform(get("/" + code)).andExpect(status().isFound()); // now cached in Redis
        assertThat(redis.hasKey("url:" + code)).isTrue();

        mockMvc.perform(delete("/api/v1/urls/" + code).with(alice.auth()))
                .andExpect(status().isNoContent());

        assertThat(redis.hasKey("url:" + code)).isFalse();
        mockMvc.perform(get("/" + code)).andExpect(status().isNotFound());
    }

    @Test
    void cannotDeleteOrEditSomeoneElsesLink() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        BrowserSession bob = signUp("bob@example.com");
        String alicesLink = createShortUrl("{\"longUrl\": \"https://example.com/alice\"}", alice.auth());
        String anonymousLink = createShortUrl("{\"longUrl\": \"https://example.com/anon\"}");

        mockMvc.perform(delete("/api/v1/urls/" + alicesLink).with(bob.auth()))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/v1/urls/" + alicesLink).with(bob.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://evil.example\"}"))
                .andExpect(status().isForbidden());
        // Anonymous links have no owner, so nobody but an admin can change them.
        mockMvc.perform(delete("/api/v1/urls/" + anonymousLink).with(bob.auth()))
                .andExpect(status().isForbidden());
        // And you must be signed in at all.
        mockMvc.perform(delete("/api/v1/urls/" + alicesLink)).andExpect(status().isUnauthorized());

        assertThat(repository.existsByShortCode(alicesLink)).isTrue();
    }

    @Test
    void adminCanDeleteAnyLink() throws Exception {
        String anonymousLink = createShortUrl("{\"longUrl\": \"https://example.com/anon\"}");
        BrowserSession admin = signUp(ADMIN_EMAIL);

        mockMvc.perform(delete("/api/v1/urls/" + anonymousLink).with(admin.auth()))
                .andExpect(status().isNoContent());
    }

    @Test
    void ownerCanChangeDestinationAndCachedRedirectFollows() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/old\"}", alice.auth());
        mockMvc.perform(get("/" + code)).andExpect(header().string("Location", "https://example.com/old"));

        mockMvc.perform(patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://example.com/new\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.longUrl").value("https://example.com/new"));

        mockMvc.perform(get("/" + code))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://example.com/new"));
    }

    @Test
    void ownerCanSetAndRemoveExpiry() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/e\"}", alice.auth());
        Instant later = Instant.now().plus(2, ChronoUnit.DAYS);

        mockMvc.perform(patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expiresAt\": \"" + later + "\"}"))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());
        mockMvc.perform(patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"removeExpiry\": true}"))
                .andExpect(jsonPath("$.expiresAt").isEmpty());
    }

    @Test
    void permanentLinksCannotChangeDestination() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl(
                "{\"longUrl\": \"https://example.com/p\", \"redirectType\": \"PERMANENT\"}", alice.auth());

        mockMvc.perform(patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://example.com/other\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void editsAreSafetyCheckedToo() throws Exception {
        // Bait-and-switch: create a harmless link, then point it somewhere malicious.
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/harmless\"}", alice.auth());
        safetyChecker.flag("https://phish.example/login", "SOCIAL_ENGINEERING");

        mockMvc.perform(patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://phish.example/login\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://bit.ly/hidden\"}"))
                .andExpect(status().isBadRequest());
    }
}
