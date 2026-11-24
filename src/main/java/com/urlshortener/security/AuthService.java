package com.urlshortener.security;

import com.urlshortener.common.ApiException;
import com.urlshortener.config.AppProperties;
import com.urlshortener.config.AuthProperties;
import com.urlshortener.id.SnowflakeIdGenerator;
import com.urlshortener.ratelimit.RateLimitDecision;
import com.urlshortener.ratelimit.RateLimitExceededException;
import com.urlshortener.ratelimit.TokenBucketRateLimiter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Locale;
import java.util.regex.Pattern;

/** Sign-up rules and brute-force protection for login. */
@Service
public class AuthService {

    static final int MIN_PASSWORD_LENGTH = 10;
    /** BCrypt only uses the first 72 bytes of a password; longer ones are rejected rather than silently truncated. */
    static final int MAX_PASSWORD_BYTES = 72;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Per-account login bucket: stops password guessing against one account from many IPs. */
    static final String LOGIN_ACCOUNT_BUCKET = "login-account";

    private final AppUserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final SnowflakeIdGenerator ids;
    private final AuthProperties authProperties;
    private final AppProperties.RateLimit rateLimit;
    private final TokenBucketRateLimiter limiter;
    private final AppUserDetailsService userDetails;
    private final Clock clock;

    public AuthService(AppUserRepository users, PasswordEncoder passwordEncoder, SnowflakeIdGenerator ids,
                       AuthProperties authProperties, AppProperties appProperties, TokenBucketRateLimiter limiter,
                       AppUserDetailsService userDetails, Clock clock) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.ids = ids;
        this.authProperties = authProperties;
        this.rateLimit = appProperties.rateLimit();
        this.limiter = limiter;
        this.userDetails = userDetails;
        this.clock = clock;
    }

    public UserPrincipal signUp(String rawEmail, String password) {
        String email = normalizeEmail(rawEmail);
        if (!EMAIL.matcher(email).matches() || email.length() > 254) {
            throw ApiException.badRequest("Enter a valid email address.");
        }
        validatePassword(password, email);
        if (users.existsByEmail(email)) {
            throw emailTaken();
        }

        Role role = authProperties.isAdminEmail(email) ? Role.ADMIN : Role.USER;
        AppUser user = new AppUser(ids.nextId(), email, passwordEncoder.encode(password), role, clock.instant());
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw emailTaken(); // two sign-ups for the same email raced each other
        }
        UserPrincipal principal = userDetails.toPrincipal(user);
        principal.eraseCredentials();
        return principal;
    }

    /** Throws 429 when an account has had too many login attempts, whichever IPs they came from. */
    public void checkLoginAllowed(String rawEmail) {
        if (!rateLimit.enabled()) {
            return;
        }
        AppProperties.Bucket bucket = rateLimit.buckets().get(LOGIN_ACCOUNT_BUCKET);
        if (bucket == null) {
            return;
        }
        RateLimitDecision decision = limiter.tryConsume(LOGIN_ACCOUNT_BUCKET + ":" + normalizeEmail(rawEmail), bucket);
        if (!decision.allowed()) {
            throw new RateLimitExceededException(decision);
        }
    }

    static void validatePassword(String password, String email) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw ApiException.badRequest("Use a password of at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw ApiException.badRequest("That password is too long (the limit is " + MAX_PASSWORD_BYTES + " bytes).");
        }
        if (password.equalsIgnoreCase(email)) {
            throw ApiException.badRequest("Your password can't be your email address.");
        }
    }

    static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static ApiException emailTaken() {
        return ApiException.conflict("Email already registered", "An account with this email already exists. Try logging in.");
    }
}
