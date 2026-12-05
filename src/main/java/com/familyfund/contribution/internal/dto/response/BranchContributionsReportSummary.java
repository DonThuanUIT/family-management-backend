package com.familyfund.contribution.internal.dto.response;

import java.math.BigDecimal;

/**
 * Phần tổng hợp của báo cáo đóng góp theo nhánh (US-69): tổng của toàn phạm vi đang xem, mức trung bình mỗi nhánh và
 * nhánh dẫn đầu — đủ để client vẽ thẻ KPI cạnh bảng so sánh.
 *
 * @param branchCount             số nhánh trong phạm vi báo cáo
 * @param contributingBranchCount số nhánh có đóng góp (trực tiếp hoặc từ nhánh con)
 * @param clanCashAmount          tiền mặt của toàn phạm vi
 * @param clanInKindAmount        hiện vật quy đổi của toàn phạm vi
 * @param clanTotalAmount         {@code clanCashAmount + clanInKindAmount}
 * @param averagePerBranch        {@code clanTotalAmount / branchCount} (0 khi không có nhánh)
 * @param topBranchId             nhánh dẫn đầu theo {@code recursiveTotalAmount}
 * @param topBranchName           tên nhánh dẫn đầu
 * @param topBranchAmount         tổng đệ quy của nhánh dẫn đầu
 */
public record BranchContributionsReportSummary(
        int branchCount,
        int contributingBranchCount,
        BigDecimal clanCashAmount,
        BigDecimal clanInKindAmount,
        BigDecimal clanTotalAmount,
        BigDecimal averagePerBranch,
        String topBranchId,
        String topBranchName,
        BigDecimal topBranchAmount
) {}