package com.urlshortener.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

/**
 * The session cookie's security attributes, set explicitly.
 *
 * <p>Spring Boot derives them from {@code server.servlet.session.cookie.*} only when it runs an embedded
 * web server; in other setups (a WAR, or MockMvc tests) it copies the servlet container's defaults, which
 * may leave the cookie readable by JavaScript. Declaring the serializer makes the attributes the same
 * everywhere, and a test asserts them.
 */
@Configuration(proxyBeanMethods = false)
public class SessionCookieConfig {

    static final String COOKIE_NAME = "SESSION";

    @Bean
    CookieSerializer cookieSerializer(@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName(COOKIE_NAME);
        serializer.setCookiePath("/");
        serializer.setUseHttpOnlyCookie(true); // JavaScript can't read it, so an XSS bug can't steal the session
        serializer.setSameSite("Lax");         // not sent on cross-site POSTs
        serializer.setUseSecureCookie(secure); // HTTPS only in production (application-prod.yml)
        return serializer;
    }
}
