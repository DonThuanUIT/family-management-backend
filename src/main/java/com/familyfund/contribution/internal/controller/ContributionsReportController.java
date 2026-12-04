package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;
import com.familyfund.contribution.internal.service.ContributionsReportService;
import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Contributions report endpoints (US-68).
 *
 * <p>Mounted on {@code /reports} (with and without the {@code /v1} prefix, like the US-14 transparency report) because
 * the resource is a report over contributions, not a contribution itself.</p>
 *
 * <p>Money-related, so it is restricted to the people who answer for the clan's books: {@code CLAN_HEAD},
 * {@code BRANCH_HEAD} and {@code ADMIN}. A plain member still has their own history at
 * {@code GET /api/v1/contributions/my-history} (US-49).</p>
 */
@RestController
@RequestMapping({"/api/v1/reports", "/api/reports"})
@RequiredArgsConstructor
public class ContributionsReportController {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 200;

    private final ContributionsReportService contributionsReportService;

    /**
     * Kết xuất danh sách đóng góp: họ tên người dâng cúng, tiền mặt, hiện vật (số lượng, ĐVT, giá trị quy đổi),
     * tình trạng hiện vật và tổng tiền.
     *
     * @param eventId  optional event filter (default: every event of the clan)
     * @param from     optional inclusive start date ({@code yyyy-MM-dd})
     * @param to       optional inclusive end date ({@code yyyy-MM-dd})
     * @param type     {@code Cash} or {@code InKind} (default: both)
     * @param branchId optional branch filter on the contributor's branch
     * @param page     zero-based page index
     * @param size     page size, capped at {@value #MAX_PAGE_SIZE}
     */
    @GetMapping("/contributions-list")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<ContributionsReportResponse>> getContributionsList(
            @RequestParam(name = "eventId", required = false) String eventId,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "branchId", required = false) String branchId,
            @RequestParam(name = "page", required = false, defaultValue = "0") int page,
            @RequestParam(name = "size", required = false, defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {

        ContributionsReportResponse response = contributionsReportService.getContributionsList(
                eventId,
                parseDate(from, "from"),
                parseDate(to, "to"),
                type,
                branchId,
                Math.max(page, 0),
                normalizeSize(size));
        return ResponseEntity.ok(ApiResponse.success(response, "Kết xuất danh sách đóng góp thành công"));
    }

    /**
     * Xuất báo cáo đóng góp ra tệp: Excel ({@code .xlsx}), CSV hoặc PDF.
     *
     * <p>Same filters as the JSON endpoint, but no paging parameters: the file always covers the whole filtered set
     * (capped at 10 000 rows — beyond that the caller must narrow the filter).</p>
     *
     * @param format {@code xlsx} (default) | {@code csv} | {@code pdf}
     */
    @GetMapping("/contributions-list/export")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<byte[]> exportContributionsList(
            @RequestParam(name = "eventId", required = false) String eventId,
            @RequestParam(name = "from", required = false) String from,
            @RequestParam(name = "to", required = false) String to,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "branchId", required = false) String branchId,
            @RequestParam(name = "format", required = false, defaultValue = "xlsx") String format) {

        ContributionsReportExportFile file = contributionsReportService.exportContributionsList(
                eventId,
                parseDate(from, "from"),
                parseDate(to, "to"),
                type,
                branchId,
                format);

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, file.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + file.filename() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(file.content());
    }

    /**
     * Parses an optional ISO date parameter ({@code yyyy-MM-dd}).
     *
     * <p>By hand instead of {@code @DateTimeFormat} so a malformed value answers 400 with the standard error envelope
     * rather than Spring's generic type-mismatch 500.</p>
     */
    private static LocalDate parseDate(String value, String parameter) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw new BadRequestException(
                    "Tham số '" + parameter + "' phải có định dạng yyyy-MM-dd, nhận được: '" + value.trim() + "'");
        }
    }

    private static int normalizeSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
