package com.urlshortener.moderation;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface LinkReportRepository extends JpaRepository<LinkReport, Long> {

    List<LinkReport> findTop100ByStatusOrderByIdDesc(ReportStatus status);

    long countByStatus(ReportStatus status);

    /** Closes every open report about a link, e.g. once an admin has disabled it. */
    @Transactional
    @Modifying
    @Query("""
            update LinkReport r set r.status = :resolved, r.resolvedAt = :now
            where r.shortCode = :code and r.status = :open
            """)
    int resolveOpenReports(@Param("code") String shortCode, @Param("now") Instant now,
                           @Param("open") ReportStatus open, @Param("resolved") ReportStatus resolved);
}
