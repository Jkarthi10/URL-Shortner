package com.urlshortener.moderation;

import com.urlshortener.common.ApiException;
import com.urlshortener.id.SnowflakeIdGenerator;
import com.urlshortener.url.ShortUrlRepository;
import com.urlshortener.url.UrlService;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;

@Service
public class ReportService {

    static final int MAX_DETAILS_LENGTH = 1000;

    private final LinkReportRepository reports;
    private final ShortUrlRepository urls;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    public ReportService(LinkReportRepository reports, ShortUrlRepository urls, SnowflakeIdGenerator ids, Clock clock) {
        this.reports = reports;
        this.urls = urls;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * @param link the short link as the visitor has it: a full URL ({@code https://host/abc}), a path, or just
     *             the code
     */
    public LinkReport report(String link, ReportReason reason, String details) {
        String code = extractCode(link);
        if (!urls.existsByShortCode(code)) {
            throw ApiException.notFound("Short URL not found", "There's no short link with the code '" + code + "'.");
        }
        String cleanDetails = details == null || details.isBlank() ? null : details.trim();
        if (cleanDetails != null && cleanDetails.length() > MAX_DETAILS_LENGTH) {
            throw ApiException.badRequest("Keep the details under " + MAX_DETAILS_LENGTH + " characters.");
        }
        return reports.save(new LinkReport(ids.nextId(), code, reason == null ? ReportReason.OTHER : reason,
                cleanDetails, clock.instant()));
    }

    public List<LinkReport> openReports() {
        return reports.findTop100ByStatusOrderByIdDesc(ReportStatus.OPEN);
    }

    /** Closes a report without acting on the link (e.g. a false alarm). */
    public LinkReport dismiss(long reportId) {
        LinkReport report = reports.findById(reportId)
                .orElseThrow(() -> ApiException.notFound("Report not found", "No report with that id."));
        report.resolve(clock.instant());
        return reports.save(report);
    }

    static String extractCode(String link) {
        String value = link == null ? "" : link.trim();
        int cut = indexOfAny(value, '?', '#');
        if (cut >= 0) {
            value = value.substring(0, cut);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        String code = value.substring(value.lastIndexOf('/') + 1);
        if (!UrlService.SHORT_CODE.matcher(code).matches()) {
            throw ApiException.badRequest("Enter the short link you want to report, e.g. https://your-host/abc123.");
        }
        return code;
    }

    private static int indexOfAny(String value, char... chars) {
        int first = -1;
        for (char c : chars) {
            int index = value.indexOf(c);
            if (index >= 0 && (first < 0 || index < first)) {
                first = index;
            }
        }
        return first;
    }
}
