package com.familyfund.event.internal.service;

import com.familyfund.event.internal.dto.response.FinancialVouchersReportResponse;

/**
 * Báo cáo chứng từ tài chính sự kiện (US-70): bảng kê phiếu tạm ứng, phiếu thu công đức, phiếu chi quyết toán và kiểm tra
 * cân đối thu — chi.
 */
public interface FinancialVouchersReportService {

    /**
     * @param eventId     sự kiện cần lập bảng kê (bắt buộc — mọi chứng từ đều thuộc một sự kiện)
     * @param voucherType optional filter: {@code Advance} / {@code Contribution} / {@code Settlement}
     * @param page        zero-based page index
     * @param size        page size (đã chuẩn hoá bởi controller)
     * @return bảng kê + cân đối thu chi
     * @throws com.familyfund.core.exception.ResourceNotFoundException khi sự kiện không thuộc dòng họ hiện hành
     * @throws com.familyfund.core.exception.BadRequestException      khi {@code voucherType} không hợp lệ
     */
    FinancialVouchersReportResponse getFinancialVouchers(String eventId, String voucherType, int page, int size);

    /**
     * Xuất bảng kê ra tệp Excel/CSV/PDF (nút "Xuất Excel/PDF" của màn hình báo cáo chứng từ).
     *
     * @param eventId     sự kiện
     * @param voucherType optional filter
     * @param format      {@code xlsx} | {@code csv} | {@code pdf}
     * @return tệp đã render
     */
    com.familyfund.core.export.ExportFile exportFinancialVouchers(String eventId, String voucherType, String format);
}