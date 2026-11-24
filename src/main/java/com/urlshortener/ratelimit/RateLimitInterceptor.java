package com.urlshortener.ratelimit;

import com.urlshortener.config.AppProperties;
import com.urlshortener.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Runs before any controller method annotated with {@link RateLimited}. Adds the standard
 * {@code X-RateLimit-*} headers and throws {@link RateLimitExceededException} (mapped to 429) when the
 * bucket is empty.
 *
 * <p>Anonymous clients are identified by {@code request.getRemoteAddr()}. With
 * {@code server.forward-headers-strategy=native}, Tomcat resolves that from {@code X-Forwarded-For}
 * only when the request came through a trusted (private-network) proxy such as an AWS ALB or Caddy, so
 * clients can't dodge the limit by sending a fake header.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private final TokenBucketRateLimiter limiter;
    private final AppProperties.RateLimit config;

    public RateLimitInterceptor(TokenBucketRateLimiter limiter, AppProperties properties) {
        this.limiter = limiter;
        this.config = properties.rateLimit();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!config.enabled() || !(handler instanceof HandlerMethod method)) {
            return true;
        }
        RateLimited annotation = method.getMethodAnnotation(RateLimited.class);
        if (annotation == null) {
            return true;
        }

        UserPrincipal user = currentUser();
        String bucketName;
        String key;
        if (user != null && !annotation.authenticated().isEmpty()) {
            bucketName = annotation.authenticated();
            key = bucketName + ":user:" + user.id();
        } else {
            bucketName = annotation.value();
            key = bucketName + ":" + request.getRemoteAddr();
        }

        AppProperties.Bucket bucket = config.buckets().get(bucketName);
        if (bucket == null) {
            throw new IllegalStateException("No rate limit bucket configured under app.rate-limit.buckets." + bucketName);
        }

        RateLimitDecision decision = limiter.tryConsume(key, bucket);
        response.setHeader("X-RateLimit-Limit", Long.toString(decision.limit()));
        response.setHeader("X-RateLimit-Remaining", Long.toString(decision.remaining()));
        if (!decision.allowed()) {
            throw new RateLimitExceededException(decision);
        }
        return true;
    }

    private static UserPrincipal currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal principal) {
            return principal;
        }
        return null;
    }
}
