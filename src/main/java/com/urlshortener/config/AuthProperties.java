package com.urlshortener.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * @param adminEmails       accounts with these emails get the ADMIN role (comma-separated in an env var)
 * @param maxApiKeysPerUser active (non-revoked) API keys allowed per account
 */
@Validated
@ConfigurationProperties(prefix = "app.auth")
public record AuthProperties(@NotNull Set<String> adminEmails, @Positive int maxApiKeysPerUser) {

    public AuthProperties {
        adminEmails = adminEmails == null ? Set.of() : adminEmails.stream()
                .map(email -> email.trim().toLowerCase(Locale.ROOT))
                .filter(email -> !email.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean isAdminEmail(String email) {
        return email != null && adminEmails.contains(email.toLowerCase(Locale.ROOT));
    }
}
