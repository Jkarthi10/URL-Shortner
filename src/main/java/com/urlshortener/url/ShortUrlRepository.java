package com.urlshortener.url;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ShortUrlRepository extends JpaRepository<ShortUrl, Long> {

    Optional<ShortUrl> findByShortCode(String shortCode);

    boolean existsByShortCode(String shortCode);

    List<ShortUrl> findByShortCodeIn(Collection<String> shortCodes);

    /** Newest first: Snowflake IDs are time-ordered, and a partial index covers (owner_id, id DESC). */
    Page<ShortUrl> findByOwnerIdOrderByIdDesc(Long ownerId, Pageable pageable);

    /**
     * Deletes at most {@code limit} long-expired links in one short transaction. The cleanup job calls
     * this in a loop, so a big backlog never turns into one huge, lock-heavy DELETE.
     */
    @Transactional
    @Modifying
    @Query(value = """
            DELETE FROM short_urls
            WHERE id IN (SELECT id FROM short_urls WHERE expires_at < :cutoff ORDER BY id LIMIT :limit)
            """, nativeQuery = true)
    int deleteExpiredBatch(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /** Active links whose last safety check is missing or stale, least recently checked first. */
    @Query(value = """
            SELECT * FROM short_urls
            WHERE disabled_at IS NULL
              AND (expires_at IS NULL OR expires_at > :now)
              AND (safety_checked_at IS NULL OR safety_checked_at < :checkedBefore)
            ORDER BY safety_checked_at NULLS FIRST, id
            LIMIT :limit
            """, nativeQuery = true)
    List<ShortUrl> findDueForSafetyCheck(@Param("now") Instant now, @Param("checkedBefore") Instant checkedBefore,
                                         @Param("limit") int limit);

    @Transactional
    @Modifying
    @Query("update ShortUrl s set s.safetyCheckedAt = :now where s.id in :ids")
    int markSafetyChecked(@Param("ids") Collection<Long> ids, @Param("now") Instant now);
}
