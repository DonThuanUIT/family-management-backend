package com.familyfund.finance.internal.service;

import com.familyfund.core.export.ExportFile;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowReportResponse;

/**
 * Báo cáo dòng tiền quỹ theo năm (US-71): tổng thu quỹ, tổng chi việc lớn, thặng dư sự kiện kết chuyển và số dư cuối kỳ
 * của từng năm, tổng hợp từ Sổ cái bất biến.
 */
public interface AnnualFundFlowReportService {

    /**
     * @param fromYear năm bắt đầu (tuỳ chọn)
     * @param toYear   năm kết thúc (tuỳ chọn)
     * @return dòng tiền từng năm + tổng hợp
     * @throws com.familyfund.core.exception.BadRequestException khi năm ngoài khoảng hợp lệ hoặc fromYear &gt; toYear
     */
    AnnualFundFlowReportResponse getAnnualFundFlow(Integer fromYear, Integer toYear);

    /**
     * Xuất báo cáo dòng tiền quỹ ra tệp Excel/CSV/PDF.
     *
     * @param fromYear năm bắt đầu (tuỳ chọn)
     * @param toYear   năm kết thúc (tuỳ chọn)
     * @param format   {@code xlsx} | {@code csv} | {@code pdf}
     * @return tệp đã render
     */
    ExportFile exportAnnualFundFlow(Integer fromYear, Integer toYear, String format);
}