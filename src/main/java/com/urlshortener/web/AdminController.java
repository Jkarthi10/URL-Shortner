package com.urlshortener.web;

import com.urlshortener.config.AppProperties;
import com.urlshortener.moderation.LinkReport;
import com.urlshortener.moderation.ModerationService;
import com.urlshortener.moderation.ReportService;
import com.urlshortener.url.ShortUrl;
import com.urlshortener.url.ShortUrlRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Moderation tools. Every endpoint here requires the ADMIN role (see SecurityConfig). */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final ReportService reportService;
    private final ModerationService moderationService;
    private final ShortUrlRepository urls;
    private final String baseUrl;
    private final Clock clock;

    public AdminController(ReportService reportService, ModerationService moderationService, ShortUrlRepository urls,
                           AppProperties properties, Clock clock) {
        this.reportService = reportService;
        this.moderationService = moderationService;
        this.urls = urls;
        this.baseUrl = properties.baseUrl();
        this.clock = clock;
    }

    /** @param link the reported link's current state, or null if it has since been deleted */
    public record ReportResponse(String id, String shortCode, String reason, String details, String status,
                                 Instant createdAt, ShortUrlResponse link) {
    }

    public record DisableRequest(@Size(max = 255) String reason) {
    }

    @GetMapping("/reports")
    public List<ReportResponse> openReports() {
        List<LinkReport> reports = reportService.openReports();
        Instant now = clock.instant();
        Map<String, ShortUrl> links = urls.findByShortCodeIn(reports.stream().map(LinkReport::getShortCode).toList())
                .stream().collect(Collectors.toMap(ShortUrl::getShortCode, Function.identity()));
        return reports.stream().map(report -> {
            ShortUrl link = links.get(report.getShortCode());
            return new ReportResponse(Long.toString(report.getId()), report.getShortCode(), report.getReason().name(),
                    report.getDetails(), report.getStatus().name(), report.getCreatedAt(),
                    link == null ? null : ShortUrlResponse.from(link, baseUrl, now));
        }).toList();
    }

    @PostMapping("/reports/{id}/dismiss")
    public ReportResponse dismiss(@PathVariable long id) {
        LinkReport report = reportService.dismiss(id);
        return new ReportResponse(Long.toString(report.getId()), report.getShortCode(), report.getReason().name(),
                report.getDetails(), report.getStatus().name(), report.getCreatedAt(), null);
    }

    @PostMapping("/urls/{code}/disable")
    public ShortUrlResponse disable(@PathVariable String code, @Valid @RequestBody(required = false) DisableRequest request) {
        ShortUrl url = moderationService.disable(code, request == null ? null : request.reason());
        return ShortUrlResponse.from(url, baseUrl, clock.instant());
    }

    @PostMapping("/urls/{code}/enable")
    public ShortUrlResponse enable(@PathVariable String code) {
        return ShortUrlResponse.from(moderationService.enable(code), baseUrl, clock.instant());
    }
}
