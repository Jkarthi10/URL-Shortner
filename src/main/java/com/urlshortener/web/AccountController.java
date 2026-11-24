package com.urlshortener.web;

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
import java.util.List;

/** The signed-in user's own links and API keys. */
@RestController
@RequestMapping("/api/v1/me")
public class AccountController {

    private final UrlService urlService;
    private final ApiKeyService apiKeyService;
    private final String baseUrl;
    private final Clock clock;

    public AccountController(UrlService urlService, ApiKeyService apiKeyService, AppProperties properties, Clock clock) {
        this.urlService = urlService;
        this.apiKeyService = apiKeyService;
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

    @GetMapping("/urls")
    public PageResponse<ShortUrlResponse> myLinks(@AuthenticationPrincipal UserPrincipal user,
                                                  @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        Page<ShortUrl> links = urlService.listOwnedBy(user.id(), page, size);
        Instant now = clock.instant();
        return new PageResponse<>(
                links.getContent().stream().map(url -> ShortUrlResponse.from(url, baseUrl, now)).toList(),
                links.getNumber(), links.getSize(), links.getTotalElements(), links.hasNext());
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
