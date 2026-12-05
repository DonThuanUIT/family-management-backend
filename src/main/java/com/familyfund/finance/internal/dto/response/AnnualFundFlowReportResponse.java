package com.familyfund.finance.internal.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Kết quả {@code GET /api/v1/reports/annual-fund-flow} (US-71): dòng tiền quỹ theo từng năm — tổng thu quỹ, tổng chi
 * việc lớn, thặng dư sự kiện kết chuyển và số dư cuối kỳ.
 *
 * <p>Mọi số liệu lấy từ Sổ cái bất biến ({@code immutable_ledgers}); số dư cuối kỳ là {@code running_balance} của bút toán
 * mới nhất trong năm đó, nên nó là con số đã được xác thực bằng chuỗi băm chứ không phải phép cộng suy diễn.</p>
 *
 * @param generatedAt thời điểm lập báo cáo
 * @param filters     khoảng năm đang xem
 * @param summary     tổng hợp trên toàn bộ khoảng năm
 * @param years        từng năm tài chính, tăng dần (bảng cân đối tài chính nhiều năm)
 * @param balanceTrend chuỗi tháng của số dư Quỹ chung để vẽ biểu đồ đường
 */
public record AnnualFundFlowReportResponse(
        Instant generatedAt,
        ReportFilters filters,
        ReportSummary summary,
        List<AnnualFundFlowYear> years,
        List<MonthlyFundBalancePoint> balanceTrend
) {
    public AnnualFundFlowReportResponse {
        years = years != null ? List.copyOf(years) : List.of();
        balanceTrend = balanceTrend != null ? List.copyOf(balanceTrend) : List.of();
    }

    /**
     * Bộ lọc năm đang áp dụng.
     *
     * @param fromYear năm bắt đầu ({@code null} = từ năm đầu tiên có dữ liệu)
     * @param toYear   năm kết thúc ({@code null} = đến năm hiện tại)
     */
    public record ReportFilters(Integer fromYear, Integer toYear) {}

    /**
     * Tổng hợp toàn bộ khoảng năm đang xem.
     *
     * @param yearCount         số năm có dữ liệu trong khoảng
     * @param openingBalance    số dư đầu kỳ của năm đầu tiên trong khoảng
     * @param totalIncome       tổng thu quỹ của cả khoảng
     * @param totalExpense      tổng chi của cả khoảng
     * @param eventSurplusTotal tổng thặng dư sự kiện kết chuyển của cả khoảng
     * @param commonFundExpense tổng chi việc lớn của cả khoảng
     * @param closingBalance    số dư cuối kỳ của năm cuối trong khoảng
     * @param consistent        mọi năm trong khoảng đều cân đối
     */
    public record ReportSummary(
            int yearCount,
            BigDecimal openingBalance,
            BigDecimal totalIncome,
            BigDecimal totalExpense,
            BigDecimal eventSurplusTotal,
            BigDecimal commonFundExpense,
            BigDecimal closingBalance,
            boolean consistent
    ) {}
}