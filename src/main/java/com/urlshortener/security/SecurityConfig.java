package com.urlshortener.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.util.Set;

/**
 * <h2>Who can do what</h2>
 * <ul>
 *   <li>Anyone: redirects, the web UI, creating links (anonymous links have stricter rate limits),
 *       reporting a link, sign-up and log-in.</li>
 *   <li>Signed in: "My links" and API keys under {@code /api/v1/me}, editing and deleting own links.</li>
 *   <li>Admins: {@code /api/v1/admin} (reports, disable/enable links).</li>
 * </ul>
 *
 * <h2>Two ways to authenticate</h2>
 * <ul>
 *   <li>Browser: email + password log-in creates a session stored in Redis (Spring Session), so any app
 *       instance can serve the user. Cookie: HttpOnly, SameSite=Lax, Secure in production.</li>
 *   <li>Scripts: {@code Authorization: Bearer usk_...} personal API keys. Stateless, no session.</li>
 * </ul>
 *
 * <h2>CSRF</h2>
 * A forged cross-site request is only dangerous if the browser attaches the victim's session cookie.
 * So a CSRF token is required on state-changing requests that carry a session; requests with no session
 * (anonymous) or with an API key (browsers never add those automatically) don't need one. That keeps the
 * anonymous API usable from curl. Every state-changing endpoint also requires a JSON body, which a
 * cross-site HTML form can't send.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";

    @Bean
    PasswordEncoder passwordEncoder() {
        // Stores "{bcrypt}$2a$10$...". The prefix lets us move to a stronger algorithm later without a migration.
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    AuthenticationManager authenticationManager(AppUserDetailsService userDetailsService, PasswordEncoder passwordEncoder) {
        // DaoAuthenticationProvider hashes a dummy password for unknown emails, so response time doesn't
        // reveal which emails have accounts.
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new DelegatingSecurityContextRepository(
                new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());
    }

    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        return new HttpSessionCsrfTokenRepository();
    }

    /** 401s are rendered by GlobalExceptionHandler, so they look like every other API error. */
    @Bean
    AuthenticationEntryPoint authenticationEntryPoint(
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        return (request, response, exception) -> resolver.resolveException(request, response, null, exception);
    }

    @Bean
    AccessDeniedHandler accessDeniedHandler(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        return (request, response, exception) -> resolver.resolveException(request, response, null, exception);
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ApiKeyService apiKeyService,
                                            SecurityContextRepository securityContextRepository,
                                            CsrfTokenRepository csrfTokenRepository,
                                            AuthenticationEntryPoint authenticationEntryPoint,
                                            AccessDeniedHandler accessDeniedHandler) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/me/**").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/urls/*").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/urls/*").authenticated()
                        .anyRequest().permitAll())
                .securityContext(context -> context.securityContextRepository(securityContextRepository))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        // Tokens go out in JSON responses (not rendered into HTML), so the plain handler is enough.
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(new SessionCsrfMatcher()))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                // Don't create a session just to remember "where to go after login": this is an API.
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable) // POST /api/v1/auth/logout does it, returning JSON
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .frameOptions(frame -> frame.deny())
                        // Controllers set Cache-Control themselves (e.g. 301 = cacheable for a year).
                        .cacheControl(cache -> cache.disable())
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy",
                                "camera=(), microphone=(), geolocation=(), payment=()")))
                // HSTS is on by default and only sent over HTTPS (behind the proxy, via X-Forwarded-Proto).
                .addFilterBefore(new ApiKeyAuthenticationFilter(apiKeyService, authenticationEntryPoint),
                        UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** CSRF protection for state-changing requests that carry a session cookie and no API key. */
    static final class SessionCsrfMatcher implements RequestMatcher {

        private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

        @Override
        public boolean matches(HttpServletRequest request) {
            if (SAFE_METHODS.contains(request.getMethod())) {
                return false;
            }
            if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
                return false;
            }
            return request.getSession(false) != null;
        }
    }
}
