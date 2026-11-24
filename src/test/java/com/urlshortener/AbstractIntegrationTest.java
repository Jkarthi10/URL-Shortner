package com.urlshortener;

import com.jayway.jsonpath.JsonPath;
import com.urlshortener.moderation.LinkReportRepository;
import com.urlshortener.security.ApiKeyRepository;
import com.urlshortener.security.AppUserRepository;
import com.urlshortener.url.ShortUrlRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Boots the full application against real PostgreSQL and Redis containers. All subclasses share one
 * Spring context (and therefore one pair of containers); state is wiped before each test.
 *
 * <p>Scheduled jobs are enabled with cron "-" (never fires), so tests can call them directly.
 */
@SpringBootTest(properties = {
        "app.rate-limit.buckets.create.capacity=5",
        "app.rate-limit.buckets.create.refill-per-second=0.01",
        "app.rate-limit.buckets.signup.capacity=20",
        "app.cleanup.enabled=true",
        "app.cleanup.cron=-",
        "app.cleanup.batch-size=10",
        "app.safety.rescan.enabled=true",
        "app.safety.rescan.cron=-",
        "app.auth.admin-emails=admin@example.com"
})
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, FakeSafetyChecker.Config.class})
@Testcontainers(disabledWithoutDocker = true)
public abstract class AbstractIntegrationTest {

    protected static final String PASSWORD = "correct horse battery staple";
    protected static final String ADMIN_EMAIL = "admin@example.com";

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected ShortUrlRepository repository;

    @Autowired
    protected AppUserRepository users;

    @Autowired
    protected ApiKeyRepository apiKeys;

    @Autowired
    protected LinkReportRepository reports;

    @Autowired
    protected FakeSafetyChecker safetyChecker;

    @BeforeEach
    void resetState() {
        reports.deleteAllInBatch();
        repository.deleteAllInBatch();
        apiKeys.deleteAllInBatch();
        users.deleteAllInBatch();
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
        safetyChecker.reset();
    }

    /** POSTs the JSON body anonymously, asserts 201 Created and returns the new short code. */
    protected String createShortUrl(String json) throws Exception {
        return createShortUrl(json, request -> request);
    }

    protected String createShortUrl(String json, RequestPostProcessor auth) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/urls")
                        .with(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.shortCode");
    }

    // ---- Accounts -------------------------------------------------------------------------

    /** A browser session: the SESSION cookie plus the CSRF token the UI would send back. */
    protected record BrowserSession(Cookie cookie, String csrfToken) {

        /** Cookie + CSRF header, as the web UI sends them. */
        public RequestPostProcessor auth() {
            return request -> {
                request.setCookies(cookie);
                request.addHeader("X-CSRF-TOKEN", csrfToken);
                return request;
            };
        }

        /** Cookie only: what a forged cross-site request would carry. */
        public RequestPostProcessor cookieOnly() {
            return request -> {
                request.setCookies(cookie);
                return request;
            };
        }
    }

    protected BrowserSession signUp(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(email, PASSWORD)))
                .andExpect(status().isCreated())
                .andReturn();
        return sessionFrom(result);
    }

    protected BrowserSession logIn(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return sessionFrom(result);
    }

    protected static String credentials(String email, String password) {
        return "{\"email\": \"" + email + "\", \"password\": \"" + password + "\"}";
    }

    protected static RequestPostProcessor bearer(String apiKey) {
        return request -> {
            request.addHeader("Authorization", "Bearer " + apiKey);
            return request;
        };
    }

    private static BrowserSession sessionFrom(MvcResult result) throws Exception {
        MockHttpServletResponse response = result.getResponse();
        Cookie cookie = response.getCookie("SESSION");
        if (cookie == null) {
            cookie = parseSetCookie(response);
        }
        String csrfToken = JsonPath.read(response.getContentAsString(), "$.csrfToken");
        return new BrowserSession(cookie, csrfToken);
    }

    private static Cookie parseSetCookie(MockHttpServletResponse response) {
        for (String header : response.getHeaders("Set-Cookie")) {
            if (header.startsWith("SESSION=")) {
                String value = header.substring("SESSION=".length()).split(";", 2)[0];
                return new Cookie("SESSION", value);
            }
        }
        throw new AssertionError("No SESSION cookie in response");
    }
}
