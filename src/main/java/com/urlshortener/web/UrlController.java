package com.urlshortener.web;

import com.urlshortener.config.AppProperties;
import com.urlshortener.ratelimit.RateLimited;
import com.urlshortener.security.UserPrincipal;
import com.urlshortener.url.Requester;
import com.urlshortener.url.ShortUrl;
import com.urlshortener.url.UrlService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Clock;

@RestController
@RequestMapping("/api/v1/urls")
public class UrlController {

    private final UrlService urlService;
    private final String baseUrl;
    private final Clock clock;

    public UrlController(UrlService urlService, AppProperties properties, Clock clock) {
        this.urlService = urlService;
        this.baseUrl = properties.baseUrl();
        this.clock = clock;
    }

    /** Anyone can create links; signed-in users own theirs and get a bigger rate limit. */
    @PostMapping
    @RateLimited(value = "create", authenticated = "create-user")
    public ResponseEntity<ShortUrlResponse> create(@Valid @RequestBody CreateShortUrlRequest request,
                                                   @AuthenticationPrincipal UserPrincipal user,
                                                   UriComponentsBuilder uriBuilder) {
        ShortUrl created = urlService.create(new UrlService.CreateCommand(
                request.longUrl(), request.customAlias(), request.expiresAt(), request.redirectType(),
                user == null ? null : user.id()));
        URI location = uriBuilder.path("/api/v1/urls/{code}").buildAndExpand(created.getShortCode()).toUri();
        return ResponseEntity.created(location).body(ShortUrlResponse.from(created, baseUrl, clock.instant()));
    }

    @GetMapping("/{code}")
    public ShortUrlResponse get(@PathVariable String code) {
        return ShortUrlResponse.from(urlService.getDetails(code), baseUrl, clock.instant());
    }

    /** Owner (or admin) only. Invalidates the cached redirect. */
    @PatchMapping("/{code}")
    public ShortUrlResponse update(@PathVariable String code, @Valid @RequestBody UpdateShortUrlRequest request,
                                   @AuthenticationPrincipal UserPrincipal user) {
        ShortUrl updated = urlService.update(code,
                new UrlService.UpdateCommand(request.longUrl(), request.expiresAt(),
                        Boolean.TRUE.equals(request.removeExpiry())),
                requester(user));
        return ShortUrlResponse.from(updated, baseUrl, clock.instant());
    }

    /** Owner (or admin) only. */
    @DeleteMapping("/{code}")
    public ResponseEntity<Void> delete(@PathVariable String code, @AuthenticationPrincipal UserPrincipal user) {
        urlService.delete(code, requester(user));
        return ResponseEntity.noContent().build();
    }

    static Requester requester(UserPrincipal user) {
        return new Requester(user.id(), user.isAdmin());
    }
}
