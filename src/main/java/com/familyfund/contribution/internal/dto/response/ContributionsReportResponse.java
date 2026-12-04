package com.familyfund.contribution.internal.dto.response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Body of {@code GET /api/v1/reports/contributions-list} (US-68).
 *
 * <p>The report echoes the filters it actually applied, returns the totals over the whole filtered set, and only then
 * the page of rows — so a client can render "trang 2/5, tổng 12.500.000đ" from a single response.</p>
 *
 * @param generatedAt server time the report was built
 * @param filters     filters that were applied (echoed for the printed/exported report header)
 * @param summary     totals over every matching contribution
 * @param rows        the requested page of contributions
 * @param page        pagination metadata of {@code rows}
 */
public record ContributionsReportResponse(
        Instant generatedAt,
        ReportFilters filters,
        ContributionsReportSummary summary,
        List<ContributionReportRow> rows,
        PageMeta page
) {

    /**
     * Filters reflected in the response.
     *
     * @param eventId  event filter, or {@code null} for the whole clan
     * @param from     inclusive start date filter, or {@code null}
     * @param to       inclusive end date filter, or {@code null}
     * @param type     {@code Cash} / {@code InKind}, or {@code null} for both
     * @param branchId branch filter, or {@code null} for the whole clan
     */
    public record ReportFilters(String eventId, LocalDate from, LocalDate to, String type, String branchId) {}

    /**
     * Pagination metadata.
     *
     * @param page          zero-based page index
     * @param size          page size actually used
     * @param totalElements number of matching contributions
     * @param totalPages    number of pages
     */
    public record PageMeta(int page, int size, long totalElements, int totalPages) {}
}
