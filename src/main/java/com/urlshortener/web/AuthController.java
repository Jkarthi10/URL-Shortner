package com.urlshortener.web;

import com.urlshortener.ratelimit.RateLimited;
import com.urlshortener.security.AuthService;
import com.urlshortener.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * JSON sign-up / log-in / log-out for the web UI. A successful sign-up or log-in creates a session (stored
 * in Redis) and returns a CSRF token, which the UI sends back as {@code X-CSRF-TOKEN} on every change.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final CsrfTokenRepository csrfTokenRepository;

    public AuthController(AuthService authService, AuthenticationManager authenticationManager,
                          SecurityContextRepository securityContextRepository, CsrfTokenRepository csrfTokenRepository) {
        this.authService = authService;
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
        this.csrfTokenRepository = csrfTokenRepository;
    }

    public record Credentials(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 200) String password) {
    }

    public record UserResponse(String id, String email, String role) {

        static UserResponse from(UserPrincipal user) {
            return new UserResponse(Long.toString(user.id()), user.email(), user.role().name());
        }
    }

    /** IDs are strings in JSON: 64-bit Snowflake IDs don't fit in a JavaScript number without losing digits. */
    public record SessionResponse(boolean authenticated, UserResponse user, String csrfToken) {

        static SessionResponse anonymous() {
            return new SessionResponse(false, null, null);
        }
    }

    @PostMapping("/signup")
    @RateLimited("signup")
    public ResponseEntity<SessionResponse> signUp(@Valid @RequestBody Credentials credentials,
                                                  HttpServletRequest request, HttpServletResponse response) {
        UserPrincipal user = authService.signUp(credentials.email(), credentials.password());
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
        String csrfToken = startSession(authentication, request, response);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new SessionResponse(true, UserResponse.from(user), csrfToken));
    }

    @PostMapping("/login")
    @RateLimited("login")
    public SessionResponse logIn(@Valid @RequestBody Credentials credentials,
                                 HttpServletRequest request, HttpServletResponse response) {
        authService.checkLoginAllowed(credentials.email());
        // Throws BadCredentialsException (-> 401 "Invalid email or password") for an unknown email or wrong password.
        Authentication authentication = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(credentials.email().trim(), credentials.password()));
        String csrfToken = startSession(authentication, request, response);
        return new SessionResponse(true, UserResponse.from((UserPrincipal) authentication.getPrincipal()), csrfToken);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logOut(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        new SecurityContextLogoutHandler().logout(request, response, authentication);
        return ResponseEntity.noContent().build();
    }

    /** Always 200, so the UI can ask "am I signed in?" without logging a failed request. */
    @GetMapping("/session")
    public SessionResponse session(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UserPrincipal user)
                || request.getSession(false) == null) {
            return SessionResponse.anonymous();
        }
        CsrfToken token = csrfTokenRepository.loadToken(request);
        if (token == null) {
            token = csrfTokenRepository.generateToken(request);
            csrfTokenRepository.saveToken(token, request, response);
        }
        return new SessionResponse(true, UserResponse.from(user), token.getToken());
    }

    /**
     * Stores the authentication in a fresh session. Changing the session id on login prevents session
     * fixation (an attacker planting a known session id before the victim logs in). The CSRF token is
     * rotated for the same reason.
     */
    private String startSession(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        HttpSession existing = request.getSession(false);
        if (existing != null) {
            request.changeSessionId();
        } else {
            request.getSession(true);
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);

        CsrfToken token = csrfTokenRepository.generateToken(request);
        csrfTokenRepository.saveToken(token, request, response);
        return token.getToken();
    }
}
