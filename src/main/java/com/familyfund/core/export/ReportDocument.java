package com.familyfund.core.export;

import java.util.List;

/**
 * Một báo cáo hoàn chỉnh để xuất ra tệp: tiêu đề, dòng thông tin (bộ lọc, thời điểm) và một hoặc nhiều khối bảng.
 *
 * <p>Mô hình này cố ý tách khỏi domain: báo cáo của từng module chỉ cần dựng {@link ReportSection} từ DTO của mình,
 * còn việc render Excel/CSV/PDF nằm một chỗ ở {@link TabularReportExporter}.</p>
 *
 * @param fileBaseName tên tệp không kèm phần mở rộng, ví dụ {@code bao-cao-dong-gop-theo-nhanh}
 * @param title        tiêu đề in ở đầu báo cáo
 * @param metaLines    các dòng thông tin dưới tiêu đề (bộ lọc, thời điểm xuất…)
 * @param sections     các khối bảng, in lần lượt
 */
public record ReportDocument(
        String fileBaseName,
        String title,
        List<String> metaLines,
        List<ReportSection> sections
) {
    public ReportDocument {
        metaLines = metaLines != null ? List.copyOf(metaLines) : List.of();
        sections = sections != null ? List.copyOf(sections) : List.of();
    }
}