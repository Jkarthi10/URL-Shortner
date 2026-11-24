package com.urlshortener.persistence;

import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

/**
 * Base class for entities whose ID is assigned by the application (a Snowflake ID).
 *
 * <p>Spring Data normally decides "insert or update?" by checking for a null ID. With assigned IDs that
 * check always says "update", so {@code save()} would run a SELECT before every INSERT. Tracking
 * newness explicitly avoids that extra round trip.
 */
@MappedSuperclass
public abstract class SnowflakeEntity implements Persistable<Long> {

    @Id
    private Long id;

    @Transient
    private boolean isNew = true;

    protected SnowflakeEntity() {
        // for JPA
    }

    protected SnowflakeEntity(long id) {
        this.id = id;
    }

    @Override
    public Long getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }
}
