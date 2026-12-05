package com.familyfund.contribution.internal.dto.response;

import java.time.Instant;
import java.util.List;

/**
 * Kết quả {@code GET /api/v1/reports/branch-contributions} (US-69): số liệu đóng góp của từng nhánh và các nhánh con,
 * so sánh mức đóng góp giữa các chi họ.
 *
 * <p>Một lần gọi trả đủ ngữ cảnh cho màn hình so sánh: bộ lọc đang áp dụng, tổng hợp toàn phạm vi, và danh sách nhánh đã
 * sắp xếp theo tổng đệ quy (kèm {@code rank} và {@code sharePercent}). Danh sách giữ phẳng + {@code parentBranchId} +
 * {@code depth} để client vừa vẽ được bảng xếp hạng vừa dựng lại được cây; chi tiết phân rã của một nhánh vẫn dùng
 * endpoint US-11 ({@code /api/v1/contributions/branches/{branchId}/recursive-summary}).</p>
 *
 * @param generatedAt thời điểm sinh báo cáo
 * @param filters     bộ lọc đang áp dụng (được echo lại)
 * @param summary     tổng hợp toàn phạm vi
 * @param branches    các nhánh, sắp xếp theo {@code recursiveTotalAmount} giảm dần
 */
public record BranchContributionsReportResponse(
        Instant generatedAt,
        ReportFilters filters,
        BranchContributionsReportSummary summary,
        List<BranchContributionReportRow> branches
) {
    public BranchContributionsReportResponse {
        branches = branches != null ? List.copyOf(branches) : List.of();
    }

    /**
     * Bộ lọc đã áp dụng.
     *
     * @param eventId       sự kiện lọc ({@code null} = mọi sự kiện của dòng họ)
     * @param eventName     tên sự kiện, chỉ có khi lọc theo sự kiện
     * @param year          năm đóng góp lọc ({@code null} = mọi năm)
     * @param branchId      giới hạn trong một cây nhánh ({@code null} = toàn dòng họ)
     * @param scopedToOwner {@code true} khi phạm vi bị giới hạn bởi quyền của người gọi (Trưởng chi)
     */
    public record ReportFilters(
            String eventId,
            String eventName,
            Integer year,
            String branchId,
            boolean scopedToOwner
    ) {}
}