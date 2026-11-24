package com.urlshortener.moderation;

import com.jayway.jsonpath.JsonPath;
import com.urlshortener.AbstractIntegrationTest;
import com.urlshortener.safety.SafetyRescanJob;
import com.urlshortener.url.ShortUrl;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Abuse protection end to end: safety checks, reports, and the admin kill switch. */
class ModerationIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private SafetyRescanJob rescanJob;

    // ---- At creation ----------------------------------------------------------------------

    @Test
    void refusesUrlsFlaggedAsMalicious() throws Exception {
        safetyChecker.flag("https://malware.example/download", "MALWARE");

        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://malware.example/download\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("malware")));
    }

    @Test
    void refusesLinksToOtherShorteners() throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://bit.ly/3abcdef\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("shorteners")));
    }

    @Test
    void recordsWhenALinkWasChecked() throws Exception {
        String checked = createShortUrl("{\"longUrl\": \"https://example.com/checked\"}");
        safetyChecker.setAvailable(false);
        String unchecked = createShortUrl("{\"longUrl\": \"https://example.com/unchecked\"}");

        assertThat(repository.findByShortCode(checked).orElseThrow().getSafetyCheckedAt()).isNotNull();
        // Accepted while the provider was down, but queued for the re-scan job.
        assertThat(repository.findByShortCode(unchecked).orElseThrow().getSafetyCheckedAt()).isNull();
    }

    // ---- Re-scan job ----------------------------------------------------------------------

    @Test
    void rescanDisablesLinksThatTurnedMaliciousAndStopsTheRedirect() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"https://compromised.example/page\"}");
        String fine = createShortUrl("{\"longUrl\": \"https://example.com/fine\"}");
        repository.findAll().forEach(url -> {
            url.markSafetyChecked(null); // pretend both are due for a re-check
            repository.save(url);
        });
        mockMvc.perform(get("/" + code)).andExpect(status().isFound()); // cached in Redis now

        safetyChecker.flag("https://compromised.example/page", "SOCIAL_ENGINEERING");
        SafetyRescanJob.Result result = rescanJob.rescanBatch();

        assertThat(result).isEqualTo(new SafetyRescanJob.Result(2, 1));
        ShortUrl disabled = repository.findByShortCode(code).orElseThrow();
        assertThat(disabled.isDisabled()).isTrue();
        assertThat(disabled.getDisabledReason()).contains("phishing");
        assertThat(redis.hasKey("url:" + code)).isFalse();
        mockMvc.perform(get("/" + code)).andExpect(status().isGone());
        mockMvc.perform(get("/" + fine)).andExpect(status().isFound());

        // Everything checked is now fresh, so an immediate second run has nothing to do.
        assertThat(rescanJob.rescanBatch()).isEqualTo(new SafetyRescanJob.Result(0, 0));
    }

    // ---- Reports and admin ----------------------------------------------------------------

    @Test
    void anyoneCanReportALink() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"https://example.com/suspicious\"}");

        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"link\": \"http://localhost:8080/" + code + "\", \"reason\": \"PHISHING\", "
                                + "\"details\": \"Asks for my bank password\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shortCode").value(code))
                .andExpect(jsonPath("$.status").value("OPEN"));

        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"link\": \"does-not-exist\", \"reason\": \"SPAM\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void adminDisablesAReportedLink() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"https://example.com/reported\"}");
        mockMvc.perform(get("/" + code)).andExpect(status().isFound()); // cached
        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"link\": \"" + code + "\", \"reason\": \"PHISHING\"}"))
                .andExpect(status().isCreated());
        BrowserSession admin = signUp(ADMIN_EMAIL);

        mockMvc.perform(get("/api/v1/admin/reports").with(admin.cookieOnly()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].shortCode").value(code))
                .andExpect(jsonPath("$[0].reason").value("PHISHING"))
                .andExpect(jsonPath("$[0].link.longUrl").value("https://example.com/reported"));

        mockMvc.perform(post("/api/v1/admin/urls/" + code + "/disable").with(admin.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"Phishing (confirmed)\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));

        // Stops redirecting at once, even though it was cached; browsers get a readable page.
        mockMvc.perform(get("/" + code)).andExpect(status().isGone())
                .andExpect(jsonPath("$.title").value("Short URL disabled"));
        mockMvc.perform(get("/" + code).header("Accept", "text/html"))
                .andExpect(status().isGone())
                .andExpect(content().string(containsString("This link has been disabled")));
        // Its report was closed automatically.
        mockMvc.perform(get("/api/v1/admin/reports").with(admin.cookieOnly()))
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(post("/api/v1/admin/urls/" + code + "/enable").with(admin.auth()))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mockMvc.perform(get("/" + code)).andExpect(status().isFound());
    }

    @Test
    void adminCanDismissAFalseAlarm() throws Exception {
        String code = createShortUrl("{\"longUrl\": \"https://example.com/legit\"}");
        String reportId = JsonPath.read(mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"link\": \"" + code + "\", \"reason\": \"SPAM\"}"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        BrowserSession admin = signUp(ADMIN_EMAIL);

        mockMvc.perform(post("/api/v1/admin/reports/" + reportId + "/dismiss").with(admin.auth()))
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        mockMvc.perform(get("/" + code)).andExpect(status().isFound());
    }

    @Test
    void ownersCannotEditADisabledLink() throws Exception {
        BrowserSession alice = signUp("alice@example.com");
        String code = createShortUrl("{\"longUrl\": \"https://example.com/x\"}", alice.auth());
        BrowserSession admin = signUp(ADMIN_EMAIL);
        mockMvc.perform(post("/api/v1/admin/urls/" + code + "/disable").with(admin.auth()))
                .andExpect(status().isOk());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/v1/urls/" + code).with(alice.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://example.com/y\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/me/urls").with(alice.cookieOnly()))
                .andExpect(jsonPath("$.items[0].status").value("DISABLED"));
    }

    @Test
    void adminEndpointsAreAdminOnly() throws Exception {
        BrowserSession user = signUp("eve@example.com");

        mockMvc.perform(get("/api/v1/admin/reports").with(user.cookieOnly()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/reports"))
                .andExpect(status().isUnauthorized());
    }
}
