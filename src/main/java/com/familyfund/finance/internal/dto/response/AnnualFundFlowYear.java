package com.familyfund.finance.internal.dto.response;

import java.math.BigDecimal;

/**
 * Một năm tài chính trong báo cáo dòng tiền quỹ (US-71).
 *
 * @param year                năm tài chính (theo giờ Việt Nam)
 * @param openingBalance      số dư đầu kỳ (= số dư cuối kỳ của năm trước, năm đầu tiên = 0)
 * @param eventSurplusTotal   tổng thặng dư sự kiện kết chuyển trong năm (âm nếu thâm hụt)
 * @param adjustmentTotal     tổng bù trừ điều chỉnh (có dấu)
 * @param commonFundExpense   tổng chi việc lớn từ quỹ chung trong năm (luôn dương)
 * @param totalIncome         tổng thu quỹ của năm (mọi bút toán dương)
 * @param totalExpense        tổng chi của năm (mọi bút toán âm, gồm chi việc lớn)
 * @param closingBalance      số dư cuối kỳ (bản ghi sổ cái mới nhất của năm)
 * @param eventCount          số sự kiện có thặng dư được kết chuyển
 * @param entryCount          số bút toán sổ cái trong năm
 * @param sealed              năm đã có bút toán khoá số dư đầu kỳ (đã kiểm toán chốt sổ)
 * @param consistent          {@code openingBalance + totalIncome - totalExpense == closingBalance}
 */
public record AnnualFundFlowYear(
        int year,
        BigDecimal openingBalance,
        BigDecimal eventSurplusTotal,
        BigDecimal adjustmentTotal,
        BigDecimal commonFundExpense,
        BigDecimal totalIncome,
        BigDecimal totalExpense,
        BigDecimal closingBalance,
        int eventCount,
        int entryCount,
        boolean sealed,
        boolean consistent
) {}