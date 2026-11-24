package com.urlshortener.moderation;

import com.urlshortener.persistence.SnowflakeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/** A visitor's report that a short link is abusive. Admins review open reports and disable links. */
@Entity
@Table(name = "link_reports")
public class LinkReport extends SnowflakeEntity {

    @Column(name = "short_code", nullable = false, length = 32)
    private String shortCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReportReason reason;

    @Column(length = 1000)
    private String details;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReportStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected LinkReport() {
        // for JPA
    }

    public LinkReport(long id, String shortCode, ReportReason reason, String details, Instant createdAt) {
        super(id);
        this.shortCode = shortCode;
        this.reason = reason;
        this.details = details;
        this.status = ReportStatus.OPEN;
        this.createdAt = createdAt;
    }

    void resolve(Instant now) {
        this.status = ReportStatus.RESOLVED;
        this.resolvedAt = now;
    }

    public String getShortCode() {
        return shortCode;
    }

    public ReportReason getReason() {
        return reason;
    }

    public String getDetails() {
        return details;
    }

    public ReportStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }
}
