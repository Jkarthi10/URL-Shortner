package com.urlshortener.web;

import com.urlshortener.analytics.ClickEventPublisher;
import com.urlshortener.ratelimit.RateLimited;
import com.urlshortener.url.RedirectTarget;
import com.urlshortener.url.RedirectType;
import com.urlshortener.url.UrlService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Duration;

@RestController
public class RedirectController {

    private final UrlService urlService;
    private final ClickEventPublisher clicks;

    public RedirectController(UrlService urlService, ClickEventPublisher clicks) {
        this.urlService = urlService;
        this.clicks = clicks;
    }

    /**
     * 301: browsers may cache the redirect for a year, so later clicks never reach us.
     * 302: {@code no-store} makes every click come back here, which keeps analytics and expiry accurate.
     * X-Cache shows whether Redis answered (HIT) or PostgreSQL did (MISS).
     *
     * <p>Short codes never contain a dot, so paths such as {@code /index.html} or {@code /favicon.svg}
     * don't match this mapping and fall through to the static web UI.
     *
     * <p>Each successful redirect hands a click event to Kafka (see {@link ClickEventPublisher}) without
     * waiting for it.
     */
    @GetMapping("/{code:[A-Za-z0-9_-]+}")
    @RateLimited("redirect")
    public ResponseEntity<Void> redirect(@PathVariable String code, HttpServletRequest request) {
        UrlService.Resolution resolution = urlService.resolve(code);
        RedirectTarget target = resolution.target();
        clicks.recordClick(code, request.getMethod(), request.getHeader(HttpHeaders.USER_AGENT));

        CacheControl cacheControl = target.redirectType() == RedirectType.PERMANENT
                ? CacheControl.maxAge(Duration.ofDays(365)).cachePublic()
                : CacheControl.noStore();

        return ResponseEntity.status(target.redirectType().status())
                .location(URI.create(target.longUrl()))
                .cacheControl(cacheControl)
                .header("X-Cache", resolution.cacheHit() ? "HIT" : "MISS")
                .build();
    }
}
