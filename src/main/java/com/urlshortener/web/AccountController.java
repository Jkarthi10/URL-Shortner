package com.urlshortener.web;

import com.urlshortener.analytics.ClickStatsService;
import com.urlshortener.common.ApiException;
import com.urlshortener.config.AppProperties;
import com.urlshortener.security.ApiKey;
import com.urlshortener.security.ApiKeyAuthentication;
import com.urlshortener.security.ApiKeyService;
import com.urlshortener.security.UserPrincipal;
import com.urlshortener.url.ShortUrl;
import com.urlshortener.url.UrlService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/** The signed-in user's own links and API keys. */
@RestController
@RequestMapping("/api/v1/me")
public class AccountController {

    private final UrlService urlService;
    private final ApiKeyService apiKeyService;
    private final ClickStatsService clickStats;
    private final String baseUrl;
    private final Clock clock;

    public AccountController(UrlService urlService, ApiKeyService apiKeyService, ClickStatsService clickStats,
                             AppProperties properties, Clock clock) {
        this.urlService = urlService;
        this.apiKeyService = apiKeyService;
        this.clickStats = clickStats;
        this.baseUrl = properties.baseUrl();
        this.clock = clock;
    }

    public record PageResponse<T>(List<T> items, int page, int size, long totalItems, boolean hasNext) {
    }

    public record ApiKeyResponse(String id, String name, String prefix, Instant createdAt, Instant lastUsedAt) {

        static ApiKeyResponse from(ApiKey key) {
            return new ApiKeyResponse(Long.toString(key.getId()), key.getName(), key.getPrefix(),
                    key.getCreatedAt(), key.getLastUsedAt());
        }
    }

    /** {@code key} is the full secret. It is returned only here, once, and never stored in plaintext. */
    public record CreatedApiKeyResponse(String id, String name, String prefix, Instant createdAt, String key) {
    }

    public record CreateApiKeyRequest(@NotBlank @Size(max = 64) String name) {
    }

    /** @param days oldest first, one entry per UTC day, zeros included, so a chart can plot it directly */
    public record LinkStatsResponse(String shortCode, long totalClicks, List<ClickStatsService.DayCount> days) {
    }

    @GetMapping("/urls")
    public PageResponse<ShortUrlResponse> myLinks(@AuthenticationPrincipal UserPrincipal user,
                                                  @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        Page<ShortUrl> links = urlService.listOwnedBy(user.id(), page, size);
        Map<Long, Long> clicks = clickStats.totals(links.getContent().stream().map(ShortUrl::getId).toList());
        Instant now = clock.instant();
        return new PageResponse<>(
                links.getContent().stream()
                        .map(url -> ShortUrlResponse.from(url, baseUrl, now, clicks.getOrDefault(url.getId(), 0L)))
                        .toList(),
                links.getNumber(), links.getSize(), links.getTotalElements(), links.hasNext());
    }

    /** Clicks per day for one of my links (admins: any link). Counts arrive from Kafka within seconds. */
    @GetMapping("/urls/{code}/stats")
    public LinkStatsResponse linkStats(@PathVariable String code, @AuthenticationPrincipal UserPrincipal user,
                                       @RequestParam(defaultValue = "30") int days) {
        ShortUrl url = urlService.getManageable(code, UrlController.requester(user));
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        return new LinkStatsResponse(url.getShortCode(),
                clickStats.totals(List.of(url.getId())).getOrDefault(url.getId(), 0L),
                clickStats.daily(url.getId(), days, today));
    }

    @GetMapping("/api-keys")
    public List<ApiKeyResponse> myApiKeys(@AuthenticationPrincipal UserPrincipal user) {
        return apiKeyService.listActive(user.id()).stream().map(ApiKeyResponse::from).toList();
    }

    @PostMapping("/api-keys")
    public ResponseEntity<CreatedApiKeyResponse> createApiKey(@Valid @RequestBody CreateApiKeyRequest request,
                                                              Authentication authentication) {
        UserPrincipal user = requireBrowserSession(authentication);
        ApiKeyService.CreatedKey created = apiKeyService.create(user.id(), request.name());
        ApiKey key = created.key();
        return ResponseEntity.status(HttpStatus.CREATED).body(new CreatedApiKeyResponse(
                Long.toString(key.getId()), key.getName(), key.getPrefix(), key.getCreatedAt(), created.plaintext()));
    }

    @DeleteMapping("/api-keys/{id}")
    public ResponseEntity<Void> revokeApiKey(@PathVariable long id, Authentication authentication) {
        UserPrincipal user = requireBrowserSession(authentication);
        apiKeyService.revoke(user.id(), id);
        return ResponseEntity.noContent().build();
    }

    /**
     * A leaked API key must not be able to mint more keys (that would let an attacker keep access after
     * the leaked key is revoked), so key management needs a signed-in browser session.
     */
    private static UserPrincipal requireBrowserSession(Authentication authentication) {
        if (authentication instanceof ApiKeyAuthentication) {
            throw ApiException.forbidden("API keys can't manage API keys. Sign in to the web app to do this.");
        }
        return (UserPrincipal) authentication.getPrincipal();
    }
}
