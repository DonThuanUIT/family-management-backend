package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.internal.dto.response.BranchContributionsReportResponse;
import com.familyfund.contribution.internal.service.BranchContributionsReportService;
import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Báo cáo đóng góp theo nhánh (US-69).
 *
 * <p>Mounted on {@code /reports} next to the US-68 contributions report, because this is a reporting view over the
 * branch tree, not a branch resource. The per-branch breakdown (US-11) stays at
 * {@code /api/v1/contributions/branches/{branchId}/recursive-summary}.</p>
 *
 * <p>Restricted to the people who answer for the clan's books. A branch head sees only their own branch and the
 * branches below it — comparing against sibling branches is a clan-head view.</p>
 */
@RestController
@RequestMapping({"/api/v1/reports", "/api/reports"})
@RequiredArgsConstructor
public class BranchContributionsReportController {

    private final BranchContributionsReportService branchContributionsReportService;

    /**
     * Số liệu đóng góp của từng nhánh và các nhánh con, so sánh mức đóng góp giữa các chi họ
     * (gọi {@code tinhTongDongGop} cho từng nhánh — US-11 — rồi xếp hạng).
     *
     * @param eventId  optional event filter
     * @param year     optional contribution year filter
     * @param branchId optional subtree scope (this branch and its descendants)
     */
    @GetMapping("/branch-contributions")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<BranchContributionsReportResponse>> getBranchContributions(
            @RequestParam(name = "eventId", required = false) String eventId,
            @RequestParam(name = "maSuKien", required = false) String maSuKien,
            @RequestParam(name = "year", required = false) String year,
            @RequestParam(name = "branchId", required = false) String branchId) {

        String effectiveEventId = (eventId != null && !eventId.isBlank()) ? eventId : maSuKien;
        BranchContributionsReportResponse response = branchContributionsReportService.getBranchContributions(
                effectiveEventId,
                parseYear(year),
                branchId);
        return ResponseEntity.ok(ApiResponse.success(
                response,
                "Tổng hợp đóng góp theo nhánh thành công"));
    }

    /**
     * Parses {@code year} by hand so a non-numeric value answers 400 with the standard error envelope instead of
     * Spring's generic type-mismatch 500 (same choice as the date parameters of US-68).
     */
    private static Integer parseYear(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            throw new BadRequestException(
                    "Tham số 'year' phải là số nguyên, nhận được: '" + value.trim() + "'");
        }
    }
}