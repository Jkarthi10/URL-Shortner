package com.urlshortener.web;

import com.urlshortener.config.AppProperties;
import com.urlshortener.ratelimit.RateLimited;
import com.urlshortener.url.ShortUrl;
import com.urlshortener.url.UrlService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/urls")
public class UrlController {

    private final UrlService urlService;
    private final String baseUrl;

    public UrlController(UrlService urlService, AppProperties properties) {
        this.urlService = urlService;
        this.baseUrl = properties.baseUrl();
    }

    @PostMapping
    @RateLimited("create")
    public ResponseEntity<ShortUrlResponse> create(@Valid @RequestBody CreateShortUrlRequest request,
                                                   UriComponentsBuilder uriBuilder) {
        ShortUrl created = urlService.create(new UrlService.CreateCommand(
                request.longUrl(), request.customAlias(), request.expiresAt(), request.redirectType()));
        URI location = uriBuilder.path("/api/v1/urls/{code}").buildAndExpand(created.getShortCode()).toUri();
        return ResponseEntity.created(location).body(ShortUrlResponse.from(created, baseUrl));
    }

    @GetMapping("/{code}")
    public ShortUrlResponse get(@PathVariable String code) {
        return ShortUrlResponse.from(urlService.getDetails(code), baseUrl);
    }
}
