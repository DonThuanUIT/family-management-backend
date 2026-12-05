package com.familyfund.contribution.internal.dto.response;

import java.math.BigDecimal;

/**
 * Một dòng của báo cáo đóng góp theo nhánh (US-69): số liệu của chính nhánh đó và số liệu đã cộng dồn toàn bộ nhánh con,
 * kèm tỷ trọng và thứ hạng để so sánh giữa các chi họ.
 *
 * <p>{@code direct*} = đóng góp của thành viên thuộc đúng nhánh này. {@code descendants*} = phần của các nhánh con bên
 * dưới. {@code recursive*} = {@code direct + descendants} — chính là giá trị mà {@code tinhTongDongGopDeQuy} trả về cho
 * nhánh này (US-11), nên hai API luôn khớp số.</p>
 *
 * @param branchId                      {@code family_branches.branch_id}
 * @param branchName                    tên chi/nhánh
 * @param parentBranchId                nhánh cha ({@code null} = nhánh gốc)
 * @param generationLevel               đời của nhánh theo phả hệ
 * @param depth                         độ sâu trong phạm vi báo cáo (0 = gốc của phạm vi đang xem)
 * @param leaf                          {@code true} nếu không có nhánh con
 * @param childBranchCount              số nhánh con trực tiếp
 * @param directMemberCount             số thành viên thuộc nhánh
 * @param directContributingMemberCount số thành viên của nhánh có đóng góp
 * @param directContributionCount       số phiếu đóng góp có ghi công cho thành viên của nhánh
 * @param directCashAmount              tiền mặt ghi công cho nhánh
 * @param directInKindAmount            giá trị hiện vật quy đổi ghi công cho nhánh
 * @param directTotalAmount             {@code directCashAmount + directInKindAmount}
 * @param descendantsCashAmount         tiền mặt của toàn bộ nhánh con
 * @param descendantsInKindAmount       hiện vật quy đổi của toàn bộ nhánh con
 * @param descendantsTotalAmount        tổng của toàn bộ nhánh con
 * @param recursiveCashAmount           {@code directCashAmount + descendantsCashAmount}
 * @param recursiveInKindAmount         {@code directInKindAmount + descendantsInKindAmount}
 * @param recursiveTotalAmount          tổng đệ quy của nhánh và các nhánh con
 * @param sharePercent                  tỷ trọng trên tổng phạm vi báo cáo (%), 2 chữ số thập phân
 * @param rank                          thứ hạng theo {@code recursiveTotalAmount} (1 = cao nhất, đồng hạng giữ cùng số)
 */
public record BranchContributionReportRow(
        String branchId,
        String branchName,
        String parentBranchId,
        Integer generationLevel,
        int depth,
        boolean leaf,
        int childBranchCount,
        int directMemberCount,
        int directContributingMemberCount,
        int directContributionCount,
        BigDecimal directCashAmount,
        BigDecimal directInKindAmount,
        BigDecimal directTotalAmount,
        BigDecimal descendantsCashAmount,
        BigDecimal descendantsInKindAmount,
        BigDecimal descendantsTotalAmount,
        BigDecimal recursiveCashAmount,
        BigDecimal recursiveInKindAmount,
        BigDecimal recursiveTotalAmount,
        BigDecimal sharePercent,
        int rank
) {}