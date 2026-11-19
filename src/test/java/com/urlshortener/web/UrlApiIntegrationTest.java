package com.urlshortener.web;

import com.urlshortener.AbstractIntegrationTest;
import com.urlshortener.url.RedirectType;
import com.urlshortener.url.ShortUrl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UrlApiIntegrationTest extends AbstractIntegrationTest {

    private static final String LONG_URL = "https://example.com/some/very/long/path?utm_source=test&id=42";

    // ---- Creating links -------------------------------------------------------------------

    @Test
    void createsShortUrlWithGeneratedBase62Code() throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", matchesPattern(".*/api/v1/urls/[0-9a-zA-Z]+$")))
                .andExpect(jsonPath("$.shortCode").value(matchesPattern("^[0-9a-zA-Z]{8,11}$")))
                .andExpect(jsonPath("$.shortUrl").value(matchesPattern("^http://localhost:8080/[0-9a-zA-Z]+$")))
                .andExpect(jsonPath("$.longUrl").value(LONG_URL))
                .andExpect(jsonPath("$.customAlias").value(false))
                .andExpect(jsonPath("$.redirectType").value("TEMPORARY"))
                .andExpect(jsonPath("$.redirectStatus").value(302));
    }

    @Test
    void returnsLinkDetails() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"" + LONG_URL + "\"}");

        mockMvc.perform(get("/api/v1/urls/" + code))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shortCode").value(code))
                .andExpect(jsonPath("$.longUrl").value(LONG_URL));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://example.com", "javascript:alert(1)", "not a url", "http://localhost:8080/loop"})
    void rejectsInvalidLongUrls(String longUrl) throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + longUrl + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void rejectsMissingLongUrlWithFieldError() throws Exception {
        mockMvc.perform(post("/api/v1/urls").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.longUrl").exists());
    }

    // ---- Redirects and cache-aside --------------------------------------------------------

    @Test
    void redirectsWith302ByDefault() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"" + LONG_URL + "\"}");

        mockMvc.perform(get("/" + code))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", LONG_URL))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void firstRedirectMissesCacheThenSubsequentRedirectsHitRedis() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"" + LONG_URL + "\"}");
        assertThat(redis.hasKey("url:" + code)).isFalse();

        mockMvc.perform(get("/" + code)).andExpect(header().string("X-Cache", "MISS"));

        assertThat(redis.opsForValue().get("url:" + code)).isEqualTo("T|-|" + LONG_URL);
        assertThat(redis.getExpire("url:" + code)).isPositive();

        mockMvc.perform(get("/" + code))
                .andExpect(status().isFound())
                .andExpect(header().string("X-Cache", "HIT"))
                .andExpect(header().string("Location", LONG_URL));
    }

    @Test
    void cachedRedirectWorksEvenIfDatabaseRowIsGone() throws Exception {
        // Proves the second request is served purely from Redis.
        String code = createShortUrl("{\"longUrl\": \"" + LONG_URL + "\"}");
        mockMvc.perform(get("/" + code)).andExpect(header().string("X-Cache", "MISS"));

        repository.deleteAll();

        mockMvc.perform(get("/" + code))
                .andExpect(status().isFound())
                .andExpect(header().string("X-Cache", "HIT"));
    }

    @Test
    void unknownCodeIs404AndIsNegativelyCached() throws Exception {
        mockMvc.perform(get("/doesNotExist"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Short URL not found"));

        assertThat(redis.opsForValue().get("url:doesNotExist")).isEqualTo("!");
        assertThat(redis.getExpire("url:doesNotExist")).isBetween(1L, 60L);
    }

    @Test
    void malformedCodesAre404WithoutTouchingTheCache() throws Exception {
        mockMvc.perform(get("/favicon.ico")).andExpect(status().isNotFound());

        assertThat(redis.keys("url:*")).isEmpty();
    }

    // ---- Custom aliases -------------------------------------------------------------------

    @Test
    void createsAndRedirectsCustomAlias() throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\", \"customAlias\": \"my-launch_2026\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shortCode").value("my-launch_2026"))
                .andExpect(jsonPath("$.shortUrl").value("http://localhost:8080/my-launch_2026"))
                .andExpect(jsonPath("$.customAlias").value(true));

        mockMvc.perform(get("/my-launch_2026"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", LONG_URL));
    }

    @Test
    void creatingAnAliasClearsItsNegativeCacheEntry() throws Exception {
        mockMvc.perform(get("/brand-new")).andExpect(status().isNotFound());
        assertThat(redis.opsForValue().get("url:brand-new")).isEqualTo("!");

        createShortUrl("{\"longUrl\": \"" + LONG_URL + "\", \"customAlias\": \"brand-new\"}");

        mockMvc.perform(get("/brand-new")).andExpect(status().isFound());
    }

    @Test
    void duplicateAliasIs409() throws Exception {
        createShortUrl("{\"longUrl\": \"" + LONG_URL + "\", \"customAlias\": \"taken\"}");

        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://other.example.com\", \"customAlias\": \"taken\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already taken")));
    }

    @Test
    void reservedAliasIs409() throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\", \"customAlias\": \"Actuator\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("reserved")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "has space", "slash/es", "emoji😀", "waaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaay-too-long"})
    void invalidAliasIs400(String alias) throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\", \"customAlias\": \"" + alias + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.customAlias").exists());
    }

    // ---- 301 vs 302 -----------------------------------------------------------------------

    @Test
    void permanentRedirectUses301AndLetsBrowsersCacheIt() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"" + LONG_URL + "\", \"redirectType\": \"PERMANENT\"}");

        mockMvc.perform(get("/" + code))
                .andExpect(status().isMovedPermanently())
                .andExpect(header().string("Location", LONG_URL))
                .andExpect(header().string("Cache-Control", containsString("max-age=31536000")));
    }

    @Test
    void permanentRedirectCannotExpire() throws Exception {
        String expiresAt = Instant.now().plus(1, ChronoUnit.DAYS).toString();
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\", \"redirectType\": \"PERMANENT\", \"expiresAt\": \"" + expiresAt + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("cannot expire")));
    }

    // ---- Expiry ---------------------------------------------------------------------------

    @Test
    void expiryMustBeInTheFuture() throws Exception {
        String expiresAt = Instant.now().minus(1, ChronoUnit.MINUTES).toString();
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\", \"expiresAt\": \"" + expiresAt + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void expiringLinkIsNeverCachedLongerThanItLives() throws Exception {
        Instant expiresAt = Instant.now().plus(30, ChronoUnit.SECONDS);
        String code = createShortUrl("{\"longUrl\": \"" + LONG_URL + "\", \"expiresAt\": \"" + expiresAt + "\"}");

        mockMvc.perform(get("/" + code)).andExpect(status().isFound());

        assertThat(redis.getExpire("url:" + code)).isBetween(1L, 30L);
    }

    @Test
    void expiredLinkIs410Gone() throws Exception {
        Instant past = Instant.now().minus(1, ChronoUnit.HOURS);
        repository.saveAndFlush(new ShortUrl(1L, "old-promo", LONG_URL, true, RedirectType.TEMPORARY,
                past.minus(1, ChronoUnit.DAYS), past));

        mockMvc.perform(get("/old-promo"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.title").value("Short URL expired"));

        assertThat(redis.hasKey("url:old-promo")).isFalse();
    }

    @Test
    void locationHeaderPointsAtTheDetailsEndpoint() throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"" + LONG_URL + "\", \"customAlias\": \"docs-link\"}"))
                .andExpect(header().string("Location", endsWith("/api/v1/urls/docs-link")));
    }
}
