package com.urlshortener.url;

import com.urlshortener.config.AppProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

/** Accepts only absolute http(s) URLs and refuses links back to this service (redirect loops). */
@Component
public class UrlValidator {

    static final int MAX_LENGTH = 2048;
    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");

    private final String ownHost;

    public UrlValidator(AppProperties properties) {
        this.ownHost = hostOf(properties.baseUrl());
    }

    /** Returns the trimmed URL if valid, otherwise throws {@link InvalidUrlRequestException}. */
    public String validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new InvalidUrlRequestException("longUrl must not be blank");
        }
        String url = rawUrl.trim();
        if (url.length() > MAX_LENGTH) {
            throw new InvalidUrlRequestException("longUrl must be at most " + MAX_LENGTH + " characters");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new InvalidUrlRequestException("longUrl is not a valid URL: " + e.getReason());
        }
        String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme == null || !ALLOWED_SCHEMES.contains(scheme)) {
            throw new InvalidUrlRequestException("longUrl must start with http:// or https://");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new InvalidUrlRequestException("longUrl must contain a host");
        }
        if (host.equalsIgnoreCase(ownHost)) {
            throw new InvalidUrlRequestException("longUrl must not point back to this shortener");
        }
        return url;
    }

    private static String hostOf(String baseUrl) {
        String host = URI.create(baseUrl).getHost();
        if (host == null) {
            throw new IllegalArgumentException("app.base-url must be an absolute URL with a host: " + baseUrl);
        }
        return host;
    }
}
