package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.internal.dto.response.BranchContributionsReportResponse;
import com.familyfund.core.export.ExportFile;

/**
 * Báo cáo đóng góp theo nhánh (US-69): gọi {@code tinhTongDongGop} — ở đây là phần cộng dồn đệ quy của US-11 — cho từng
 * chi họ, gồm cả các nhánh con, rồi so sánh mức đóng góp giữa các chi.
 */
public interface BranchContributionsReportService {

    /**
     * @param eventId  optional event filter ({@code null} = every event of the clan)
     * @param year     optional contribution year filter ({@code null} = every year)
     * @param branchId optional subtree scope: only this branch and its descendants
     * @return per-branch totals (direct + rolled-up), ranking and share of the clan total
     * @throws com.familyfund.core.exception.ResourceNotFoundException when the event or branch is not in the clan
     * @throws com.familyfund.core.exception.BadRequestException      when {@code year} is out of range
     */
    BranchContributionsReportResponse getBranchContributions(String eventId, Integer year, String branchId);

    /**
     * Xuất cùng báo cáo trên ra tệp Excel ({@code xlsx}), CSV hoặc PDF.
     *
     * @param eventId  optional event filter
     * @param year     optional contribution year filter
     * @param branchId optional subtree scope
     * @param format   {@code xlsx} | {@code csv} | {@code pdf}
     * @return tệp đã render (nội dung, tên tệp, MIME type)
     */
    ExportFile exportBranchContributions(String eventId, Integer year, String branchId, String format);
}