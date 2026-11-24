package com.urlshortener.security;

import com.urlshortener.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthIntegrationTest extends AbstractIntegrationTest {

    @Test
    void signUpCreatesAccountAndSignsIn() throws Exception {
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("  Alice@Example.COM ", PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.user.email").value("alice@example.com"))
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andExpect(jsonPath("$.user.id").isString())
                .andExpect(jsonPath("$.csrfToken").isNotEmpty())
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                .andExpect(header().string("Set-Cookie", containsString("SameSite=Lax")));

        AppUser saved = users.findByEmail("alice@example.com").orElseThrow();
        assertThat(saved.getPasswordHash()).startsWith("{bcrypt}$2").doesNotContain(PASSWORD);
    }

    @Test
    void sessionEndpointReflectsSignInState() throws Exception {
        mockMvc.perform(get("/api/v1/auth/session"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false))
                .andExpect(header().doesNotExist("Set-Cookie")); // anonymous visitors get no session

        BrowserSession session = signUp("bob@example.com");

        mockMvc.perform(get("/api/v1/auth/session").with(session.cookieOnly()))
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.user.email").value("bob@example.com"))
                .andExpect(jsonPath("$.csrfToken").value(session.csrfToken()));
    }

    @Test
    void sessionsLiveInRedis() throws Exception {
        signUp("carol@example.com");

        assertThat(redis.keys("url-shortener:session:*")).isNotEmpty();
    }

    @Test
    void duplicateEmailIs409() throws Exception {
        signUp("dave@example.com");

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("DAVE@example.com", PASSWORD)))
                .andExpect(status().isConflict());
    }

    @Test
    void weakPasswordAndBadEmailAre400() throws Exception {
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("erin@example.com", "short")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("at least 10")));
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("not-an-email", PASSWORD)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void logInWithCorrectPassword() throws Exception {
        signUp("frank@example.com");

        BrowserSession session = logIn("FRANK@example.com", PASSWORD);

        mockMvc.perform(get("/api/v1/auth/session").with(session.cookieOnly()))
                .andExpect(jsonPath("$.user.email").value("frank@example.com"));
    }

    @Test
    void wrongPasswordAndUnknownEmailGiveTheSameAnswer() throws Exception {
        signUp("grace@example.com");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("grace@example.com", "wrong password!!")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password."));
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("nobody@example.com", "wrong password!!")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password."));
    }

    @Test
    void repeatedLoginAttemptsOnOneAccountAreRateLimited() throws Exception {
        signUp("heidi@example.com");

        // The per-account bucket allows 5 attempts, from any mix of IPs.
        for (int i = 0; i < 5; i++) {
            String ip = "198.51.100." + (10 + i);
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(request -> { request.setRemoteAddr(ip); return request; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(credentials("heidi@example.com", "guess number " + i)))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/v1/auth/login")
                        .with(request -> { request.setRemoteAddr("203.0.113.50"); return request; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("heidi@example.com", PASSWORD)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void logOutEndsTheSession() throws Exception {
        BrowserSession session = signUp("ivan@example.com");

        mockMvc.perform(post("/api/v1/auth/logout").with(session.auth()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/auth/session").with(session.cookieOnly()))
                .andExpect(jsonPath("$.authenticated").value(false));
        mockMvc.perform(get("/api/v1/me/urls").with(session.cookieOnly()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void loginChangesTheSessionId() throws Exception {
        signUp("judy@example.com");
        BrowserSession first = logIn("judy@example.com", PASSWORD);

        // Log in again while already holding a session: the id must change (no session fixation).
        var result = mockMvc.perform(post("/api/v1/auth/login")
                        .with(first.auth())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("judy@example.com", PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie).startsWith("SESSION=").doesNotContain(first.cookie().getValue());
    }

    // ---- CSRF -----------------------------------------------------------------------------

    @Test
    void stateChangingRequestsWithASessionNeedTheCsrfToken() throws Exception {
        BrowserSession session = signUp("mallory-victim@example.com");
        String body = "{\"longUrl\": \"https://example.com/csrf\"}";

        // A forged cross-site request carries the cookie but can't know the token.
        mockMvc.perform(post("/api/v1/urls").with(session.cookieOnly())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value(containsString("CSRF")));

        mockMvc.perform(post("/api/v1/urls").with(session.cookieOnly())
                        .header("X-CSRF-TOKEN", "not-the-token")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/urls").with(session.auth())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    @Test
    void anonymousApiUseNeedsNoCsrfToken() throws Exception {
        // No session cookie means nothing for an attacker to ride on, so curl-style use keeps working.
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"longUrl\": \"https://example.com/anon\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void protectedEndpointsNeedSignIn() throws Exception {
        mockMvc.perform(get("/api/v1/me/urls"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Sign in to do this."));
    }

    @Test
    void configuredAdminEmailGetsAdminRole() throws Exception {
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(ADMIN_EMAIL, PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.user.role").value("ADMIN"));
    }
}
