package com.urlshortener.web;

import com.urlshortener.AbstractIntegrationTest;
import com.urlshortener.url.RedirectType;
import com.urlshortener.url.ShortUrl;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The static web UI, and the HTML error pages people see when they click a dead link. */
class WebUiIntegrationTest extends AbstractIntegrationTest {

    private static final String BROWSER_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

    // ---- Static UI ------------------------------------------------------------------------

    @Test
    void rootServesTheWebUi() throws Exception {
        mockMvc.perform(get("/").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));

        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("id=\"shorten-form\"")));
    }

    @Test
    void servesStaticAssets() throws Exception {
        mockMvc.perform(get("/assets/app.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/api/v1/urls")));
        mockMvc.perform(get("/assets/app.css"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/css"));
        mockMvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk());
    }

    @Test
    void staticFilesAreNeverTreatedAsShortCodes() throws Exception {
        mockMvc.perform(get("/index.html")).andExpect(status().isOk());
        mockMvc.perform(get("/favicon.svg")).andExpect(status().isOk());

        // The redirect endpoint never ran, so nothing was looked up or negatively cached.
        assertThat(redis.keys("url:*")).isEmpty();
        assertThat(redis.keys("rate:redirect:*")).isEmpty();
    }

    // ---- Browser-friendly error pages -----------------------------------------------------

    @Test
    void browserGetsHtmlPageForUnknownLink() throws Exception {
        mockMvc.perform(get("/no-such-link").header("Accept", BROWSER_ACCEPT))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("Link not found")))
                .andExpect(content().string(containsString("href=\"/\"")))
                .andExpect(content().string(not(containsString("{{"))));
    }

    @Test
    void browserGetsHtmlPageForExpiredLink() throws Exception {
        Instant past = Instant.now().minus(1, ChronoUnit.HOURS);
        repository.saveAndFlush(new ShortUrl(2L, "ended", "https://example.com", true, RedirectType.TEMPORARY,
                past.minus(1, ChronoUnit.DAYS), past));

        mockMvc.perform(get("/ended").header("Accept", BROWSER_ACCEPT))
                .andExpect(status().isGone())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("This link has expired")));
    }

    @Test
    void browserGetsHtmlPageForUnknownStaticPath() throws Exception {
        mockMvc.perform(get("/old-page.html").header("Accept", BROWSER_ACCEPT))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("Page not found")));
    }

    @Test
    void apiClientsStillGetJsonProblemDetails() throws Exception {
        // curl sends Accept: */*
        mockMvc.perform(get("/no-such-link").header("Accept", "*/*"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Short URL not found"));

        // API paths always answer JSON, even to a browser
        mockMvc.perform(get("/api/v1/urls/no-such-link").header("Accept", BROWSER_ACCEPT))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Content-Type", containsString("json")));
    }
}
