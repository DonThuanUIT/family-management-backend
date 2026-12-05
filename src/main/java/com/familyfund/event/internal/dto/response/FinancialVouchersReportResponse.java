package com.familyfund.event.internal.dto.response;

import com.familyfund.event.api.dto.EventStatus;

import java.time.Instant;
import java.util.List;

/**
 * Kết quả {@code GET /api/v1/reports/financial-vouchers} (US-70): bảng kê toàn bộ chứng từ tài chính của một sự kiện —
 * phiếu tạm ứng, phiếu thu công đức, phiếu chi quyết toán — kèm phần kiểm tra cân đối thu — chi.
 *
 * @param generatedAt thời điểm lập báo cáo
 * @param event       thông tin sự kiện đang xem
 * @param filters     bộ lọc đang áp dụng (loại chứng từ)
 * @param summary     cân đối thu — chi và số lượng theo loại
 * @param vouchers    trang hiện tại của bảng kê (mới nhất trước)
 * @param page        thông tin phân trang của **toàn bộ** bảng kê đã lọc
 */
public record FinancialVouchersReportResponse(
        Instant generatedAt,
        EventRef event,
        ReportFilters filters,
        FinancialVouchersReportSummary summary,
        List<FinancialVoucherRow> vouchers,
        PageMeta page
) {
    public FinancialVouchersReportResponse {
        vouchers = vouchers != null ? List.copyOf(vouchers) : List.of();
    }

    /**
     * Thông tin sự kiện trên đầu báo cáo.
     */
    public record EventRef(
            String eventId,
            String eventName,
            String clanId,
            EventStatus status,
            Instant eventDatetime,
            Instant closedAt,
            String location
    ) {}

    /**
     * Bộ lọc đang áp dụng.
     *
     * @param voucherType {@code Advance} / {@code Contribution} / {@code Settlement}; {@code null} = mọi loại
     */
    public record ReportFilters(String voucherType) {}

    /**
     * Phân trang của bảng kê đã lọc.
     */
    public record PageMeta(int page, int size, long totalElements, int totalPages) {}
}