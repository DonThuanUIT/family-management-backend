package com.familyfund.event.internal.dto.response;

import java.math.BigDecimal;
import java.util.List;

/**
 * Phần tổng hợp của báo cáo chứng từ tài chính sự kiện (US-70): cân đối thu — chi và số lượng chứng từ theo loại.
 *
 * <p>Công thức cân đối trùng với báo cáo minh bạch US-14 để hai báo cáo không mâu thuẫn:</p>
 * <ul>
 *   <li>{@code totalIncome = cashIncome + inKindIncome} (hiện vật đã trả lại không tính).</li>
 *   <li>{@code totalExpense} = tổng phiếu chi đã hợp lệ/tất toán.</li>
 *   <li>{@code pendingExpense} = phiếu chi đang chờ đối soát / cần giải trình (chưa cộng vào chi).</li>
 *   <li>{@code balance = totalIncome - totalExpense}; {@code balanceStatus} = SURPLUS / DEFICIT / BALANCED.</li>
 * </ul>
 *
 * @param totalIncome      tổng thu (tiền mặt + hiện vật quy đổi)
 * @param cashIncome       tổng thu tiền mặt
 * @param inKindIncome     tổng giá trị hiện vật quy đổi (không gồm hiện vật đã trả lại)
 * @param totalExpense     tổng chi thực tế đã tất toán
 * @param pendingExpense   tổng chi đang chờ đối soát/giải trình
 * @param balance          {@code totalIncome - totalExpense}
 * @param balanceStatus    {@code SURPLUS} / {@code DEFICIT} / {@code BALANCED}
 * @param balanced         {@code true} khi thu bằng chi
 * @param voucherCount     tổng số chứng từ trong phạm vi báo cáo
 * @param advanceCount     số phiếu tạm ứng
 * @param contributionCount số phiếu thu công đức
 * @param settlementCount  số phiếu chi quyết toán
 * @param byType           tổng hợp theo từng loại chứng từ
 */
public record FinancialVouchersReportSummary(
        BigDecimal totalIncome,
        BigDecimal cashIncome,
        BigDecimal inKindIncome,
        BigDecimal totalExpense,
        BigDecimal pendingExpense,
        BigDecimal balance,
        String balanceStatus,
        boolean balanced,
        int voucherCount,
        int advanceCount,
        int contributionCount,
        int settlementCount,
        List<TypeTotal> byType
) {
    public FinancialVouchersReportSummary {
        byType = byType != null ? List.copyOf(byType) : List.of();
    }

    /**
     * Tổng hợp một loại chứng từ.
     *
     * @param voucherType loại chứng từ
     * @param count       số chứng từ
     * @param totalAmount tổng số tiền
     * @param settledCount số chứng từ đã tất toán
     */
    public record TypeTotal(String voucherType, int count, BigDecimal totalAmount, int settledCount) {}
}