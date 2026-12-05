package com.familyfund.finance.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.export.ExportFile;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowReportResponse;
import com.familyfund.finance.internal.service.AnnualFundFlowReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Báo cáo sức khỏe tài chính dòng họ (US-71): dòng tiền quỹ theo năm, tổng hợp từ Sổ cái bất biến.
 *
 * <p>Mounted on {@code /reports} (with and without the {@code /v1} prefix) next to the US-68/US-69/US-70 reports. The
 * numbers come from {@code immutable_ledgers}, so this report is the ledger view of the fund — the per-year closing
 * balance is the running balance of the last sealed entry, not a recomputed sum.</p>
 *
 * <p>Restricted to the clan head and administrators: it exposes the clan-wide common fund, which branch heads do not
 * manage.</p>
 */
@RestController
@RequestMapping({"/api/v1/reports", "/api/reports"})
@RequiredArgsConstructor
public class AnnualFundFlowReportController {

    private final AnnualFundFlowReportService annualFundFlowReportService;

    /**
     * Bảng cân đối tài chính nhiều năm + biến động số dư Quỹ chung theo tháng.
     *
     * @param fromYear optional first fiscal year (default: the earliest year in the ledger)
     * @param toYear   optional last fiscal year (default: the current year)
     */
    @GetMapping("/annual-fund-flow")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<AnnualFundFlowReportResponse>> getAnnualFundFlow(
            @RequestParam(name = "fromYear", required = false) String fromYear,
            @RequestParam(name = "toYear", required = false) String toYear) {

        AnnualFundFlowReportResponse response = annualFundFlowReportService.getAnnualFundFlow(
                parseYear(fromYear, "fromYear"),
                parseYear(toYear, "toYear"));
        return ResponseEntity.ok(ApiResponse.success(
                response,
                "Tổng hợp dòng tiền quỹ theo năm thành công"));
    }

    /**
     * Xuất báo cáo dòng tiền quỹ ra tệp: bảng cân đối nhiều năm + chuỗi tháng của số dư Quỹ chung.
     *
     * @param format {@code xlsx} (mặc định) | {@code csv} | {@code pdf}
     */
    @GetMapping("/annual-fund-flow/export")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<byte[]> exportAnnualFundFlow(
            @RequestParam(name = "fromYear", required = false) String fromYear,
            @RequestParam(name = "toYear", required = false) String toYear,
            @RequestParam(name = "format", required = false, defaultValue = "xlsx") String format) {

        ExportFile file = annualFundFlowReportService.exportAnnualFundFlow(
                parseYear(fromYear, "fromYear"),
                parseYear(toYear, "toYear"),
                format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, file.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.filename() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(file.content());
    }

    /** Parsed by hand so a malformed year answers 400 with the standard envelope instead of Spring's 500. */
    private static Integer parseYear(String value, String parameter) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            throw new BadRequestException(
                    "Tham số '" + parameter + "' phải là số nguyên, nhận được: '" + value.trim() + "'");
        }
    }
}