package com.urlshortener.url;

import com.urlshortener.persistence.SnowflakeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "short_urls")
public class ShortUrl extends SnowflakeEntity {

    @Column(name = "short_code", nullable = false, length = 32)
    private String shortCode;

    @Column(name = "long_url", nullable = false, length = 2048)
    private String longUrl;

    @Column(name = "custom_alias", nullable = false)
    private boolean customAlias;

    @Enumerated(EnumType.STRING)
    @Column(name = "redirect_type", nullable = false, length = 16)
    private RedirectType redirectType;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    /** Null for links created anonymously. */
    @Column(name = "owner_id")
    private Long ownerId;

    @Column(name = "disabled_at")
    private Instant disabledAt;

    @Column(name = "disabled_reason", length = 255)
    private String disabledReason;

    @Column(name = "safety_checked_at")
    private Instant safetyCheckedAt;

    protected ShortUrl() {
        // for JPA
    }

    public ShortUrl(long id, String shortCode, String longUrl, boolean customAlias,
                    RedirectType redirectType, Instant createdAt, Instant expiresAt) {
        this(id, shortCode, longUrl, customAlias, redirectType, createdAt, expiresAt, null);
    }

    public ShortUrl(long id, String shortCode, String longUrl, boolean customAlias,
                    RedirectType redirectType, Instant createdAt, Instant expiresAt, Long ownerId) {
        super(id);
        this.shortCode = shortCode;
        this.longUrl = longUrl;
        this.customAlias = customAlias;
        this.redirectType = redirectType;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.ownerId = ownerId;
    }

    public enum Status { ACTIVE, EXPIRED, DISABLED }

    public Status status(Instant now) {
        if (isDisabled()) {
            return Status.DISABLED;
        }
        return isExpired(now) ? Status.EXPIRED : Status.ACTIVE;
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    public boolean isDisabled() {
        return disabledAt != null;
    }

    public boolean isOwnedBy(Long userId) {
        return ownerId != null && Objects.equals(ownerId, userId);
    }

    public void disable(String reason, Instant now) {
        this.disabledAt = now;
        this.disabledReason = reason;
    }

    public void enable() {
        this.disabledAt = null;
        this.disabledReason = null;
    }

    /** @param checkedAt when the destination was last verified, or null to queue it for the re-scan job */
    public void markSafetyChecked(Instant checkedAt) {
        this.safetyCheckedAt = checkedAt;
    }

    void changeDestination(String newLongUrl) {
        this.longUrl = newLongUrl;
    }

    void changeExpiry(Instant newExpiresAt) {
        this.expiresAt = newExpiresAt;
    }

    public String getShortCode() {
        return shortCode;
    }

    public String getLongUrl() {
        return longUrl;
    }

    public boolean isCustomAlias() {
        return customAlias;
    }

    public RedirectType getRedirectType() {
        return redirectType;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public Instant getDisabledAt() {
        return disabledAt;
    }

    public String getDisabledReason() {
        return disabledReason;
    }

    public Instant getSafetyCheckedAt() {
        return safetyCheckedAt;
    }
}
