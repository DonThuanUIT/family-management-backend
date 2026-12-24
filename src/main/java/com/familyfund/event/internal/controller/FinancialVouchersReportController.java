package com.familyfund.event.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.export.ExportFile;
import com.familyfund.event.internal.dto.response.FinancialVouchersReportResponse;
import com.familyfund.event.internal.service.FinancialVouchersReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Báo cáo chứng từ tài chính sự kiện (US-70) — màn hình "Báo cáo Chứng từ Tài chính Sự kiện".
 *
 * <p>Mounted on {@code /reports} next to the US-68/US-69 reports (with and without the {@code /v1} prefix). The event is
 * a required query parameter rather than a path segment because the resource is the clan's voucher ledger, filtered by
 * event.</p>
 *
 * <p>Restricted to the people who answer for the event's money; a plain member still sees the transparency summary at
 * {@code GET /api/v1/events/{eventId}/transparency-report} (US-14), which does not expose individual advances.</p>
 */
@RestController
@RequestMapping({"/api/v1/reports", "/api/reports"})
@RequiredArgsConstructor
public class FinancialVouchersReportController {

    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 200;

    private final FinancialVouchersReportService financialVouchersReportService;

    /**
     * Bảng kê toàn bộ chứng từ tài chính của sự kiện: phiếu tạm ứng, phiếu thu công đức, phiếu chi quyết toán, kèm kiểm
     * tra cân đối thu — chi.
     *
     * @param eventId     sự kiện cần lập bảng kê (bắt buộc)
     * @param voucherType optional filter: {@code Advance} / {@code Contribution} / {@code Settlement}
     * @param page        zero-based page index
     * @param size        page size, capped at {@value #MAX_PAGE_SIZE}
     */
    @GetMapping("/financial-vouchers")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN') or (#eventId != null and @eventSecurity.hasContextualReadRole(#eventId, 'EventTreasurer', 'HeadOfOrganizer'))")
    public ResponseEntity<ApiResponse<FinancialVouchersReportResponse>> getFinancialVouchers(
            @RequestParam(name = "eventId", required = false) String eventId,
            @RequestParam(name = "voucherType", required = false) String voucherType,
            @RequestParam(name = "page", required = false, defaultValue = "0") String page,
            @RequestParam(name = "size", required = false, defaultValue = "" + DEFAULT_PAGE_SIZE) String size) {

        FinancialVouchersReportResponse response = financialVouchersReportService.getFinancialVouchers(
                eventId,
                voucherType,
                Math.max(parseInt(page, "page", 0), 0),
                normalizeSize(parseInt(size, "size", DEFAULT_PAGE_SIZE)));
        return ResponseEntity.ok(ApiResponse.success(response, "Tổng hợp chứng từ tài chính sự kiện thành công"));
    }

    /**
     * Xuất bảng kê chứng từ ra tệp (nút "Xuất Excel/PDF"): cùng bộ lọc với bản JSON, không phân trang.
     *
     * @param format {@code xlsx} (mặc định) | {@code csv} | {@code pdf}
     */
    @GetMapping("/financial-vouchers/export")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN') or (#eventId != null and @eventSecurity.hasContextualReadRole(#eventId, 'EventTreasurer', 'HeadOfOrganizer'))")
    public ResponseEntity<byte[]> exportFinancialVouchers(
            @RequestParam(name = "eventId", required = false) String eventId,
            @RequestParam(name = "voucherType", required = false) String voucherType,
            @RequestParam(name = "format", required = false, defaultValue = "xlsx") String format) {

        ExportFile file = financialVouchersReportService.exportFinancialVouchers(eventId, voucherType, format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, file.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.filename() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(file.content());
    }

    /** Parsed by hand so a malformed value answers 400 with the standard envelope instead of Spring's 500. */
    private static int parseInt(String value, String parameter, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            throw new BadRequestException(
                    "Tham số '" + parameter + "' phải là số nguyên, nhận được: '" + value.trim() + "'");
        }
    }

    private static int normalizeSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}