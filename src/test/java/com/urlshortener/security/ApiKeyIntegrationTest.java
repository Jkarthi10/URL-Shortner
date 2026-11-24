package com.urlshortener.security;

import com.jayway.jsonpath.JsonPath;
import com.urlshortener.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiKeyIntegrationTest extends AbstractIntegrationTest {

    private record CreatedKey(String id, String key) {
    }

    private CreatedKey createKey(BrowserSession session, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/me/api-keys").with(session.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value(startsWith("usk_")))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        return new CreatedKey(JsonPath.read(body, "$.id"), JsonPath.read(body, "$.key"));
    }

    @Test
    void keyIsShownOnceAndOnlyItsHashIsStored() throws Exception {
        BrowserSession session = signUp("kim@example.com");
        CreatedKey created = createKey(session, "CI pipeline");

        assertThat(created.key()).hasSize(4 + 43);
        ApiKey stored = apiKeys.findAll().getFirst();
        assertThat(stored.getPrefix()).isEqualTo(created.key().substring(0, 12));

        // Listing shows the prefix, never the key.
        String listing = mockMvc.perform(get("/api/v1/me/api-keys").with(session.cookieOnly()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("CI pipeline"))
                .andExpect(jsonPath("$[0].key").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(listing).doesNotContain(created.key());
    }

    @Test
    void keyAuthenticatesApiCallsAsItsOwner() throws Exception {
        BrowserSession session = signUp("lee@example.com");
        CreatedKey created = createKey(session, "script");

        String code = createShortUrl("{\"longUrl\": \"https://example.com/via-key\"}", bearer(created.key()));

        assertThat(repository.findByShortCode(code).orElseThrow().getOwnerId())
                .isEqualTo(users.findByEmail("lee@example.com").orElseThrow().getId());
        mockMvc.perform(get("/api/v1/me/urls").with(bearer(created.key())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].shortCode").value(code))
                .andExpect(header().doesNotExist("Set-Cookie")); // stateless: no session for scripts

        assertThat(apiKeys.findAll().getFirst().getLastUsedAt()).isNotNull();
    }

    @Test
    void signedInCreatesUseTheBiggerPerAccountBucket() throws Exception {
        BrowserSession session = signUp("max@example.com");
        CreatedKey created = createKey(session, "bulk");

        // The anonymous bucket is 5 in tests; signed-in users get the "create-user" bucket (100).
        for (int i = 0; i < 8; i++) {
            mockMvc.perform(post("/api/v1/urls").with(bearer(created.key()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"longUrl\": \"https://example.com/bulk/" + i + "\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(header().string("X-RateLimit-Limit", "100"));
        }
    }

    @Test
    void invalidOrRevokedKeysAre401() throws Exception {
        mockMvc.perform(get("/api/v1/me/urls").with(bearer("usk_not-a-real-key")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid or revoked API key."));

        BrowserSession session = signUp("nina@example.com");
        CreatedKey created = createKey(session, "temp");
        mockMvc.perform(delete("/api/v1/me/api-keys/" + created.id()).with(session.auth()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/me/urls").with(bearer(created.key())))
                .andExpect(status().isUnauthorized());
        // A bad key is rejected even on public endpoints, rather than silently treated as anonymous.
        mockMvc.perform(post("/api/v1/urls").with(bearer(created.key()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://example.com\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void apiKeysCannotManageApiKeys() throws Exception {
        BrowserSession session = signUp("oscar@example.com");
        CreatedKey created = createKey(session, "leaked");

        mockMvc.perform(post("/api/v1/me/api-keys").with(bearer(created.key()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"persistence\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/me/api-keys/" + created.id()).with(bearer(created.key())))
                .andExpect(status().isForbidden());
    }

    @Test
    void cannotRevokeSomeoneElsesKey() throws Exception {
        CreatedKey victimKey = createKey(signUp("peggy@example.com"), "victim");
        BrowserSession attacker = signUp("trent@example.com");

        mockMvc.perform(delete("/api/v1/me/api-keys/" + victimKey.id()).with(attacker.auth()))
                .andExpect(status().isNotFound());
    }
}
