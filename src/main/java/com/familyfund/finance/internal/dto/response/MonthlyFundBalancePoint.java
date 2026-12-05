package com.familyfund.finance.internal.dto.response;

import java.math.BigDecimal;

/**
 * Một điểm trên biểu đồ đường biến động số dư Quỹ chung (US-71).
 *
 * <p>Dùng cho màn hình "Báo cáo Sức khỏe Tài chính Dòng họ": đường số dư theo thời gian, kèm thu/chi của tháng để có thể
 * hiển thị cột hoặc tooltip. Điểm cuối của một năm luôn bằng {@code closingBalance} của năm đó trong bảng cân đối, vì cả
 * hai đều lấy từ {@code running_balance} của bút toán mới nhất.</p>
 *
 * @param period         kỳ dạng {@code YYYY-MM} (giờ Việt Nam)
 * @param year           năm
 * @param month          tháng (1..12)
 * @param income         tổng thu trong tháng
 * @param expense        tổng chi trong tháng
 * @param closingBalance số dư cuối tháng
 */
public record MonthlyFundBalancePoint(
        String period,
        int year,
        int month,
        BigDecimal income,
        BigDecimal expense,
        BigDecimal closingBalance
) {}