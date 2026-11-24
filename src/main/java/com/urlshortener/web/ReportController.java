package com.urlshortener.web;

import com.urlshortener.moderation.LinkReport;
import com.urlshortener.moderation.ReportReason;
import com.urlshortener.moderation.ReportService;
import com.urlshortener.ratelimit.RateLimited;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Anyone can report an abusive link; admins review the reports. */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {

    private final ReportService reportService;

    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    /** @param link the short link, as a full URL or just the code */
    public record CreateReportRequest(@NotBlank @Size(max = 300) String link, @NotNull ReportReason reason,
                                      @Size(max = 1000) String details) {
    }

    public record ReportReceipt(String id, String shortCode, String status) {
    }

    @PostMapping
    @RateLimited("report")
    public ResponseEntity<ReportReceipt> report(@Valid @RequestBody CreateReportRequest request) {
        LinkReport report = reportService.report(request.link(), request.reason(), request.details());
        return ResponseEntity.status(HttpStatus.CREATED).body(
                new ReportReceipt(Long.toString(report.getId()), report.getShortCode(), report.getStatus().name()));
    }
}
