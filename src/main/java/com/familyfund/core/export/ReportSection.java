package com.familyfund.core.export;

import java.util.List;

/**
 * Một khối bảng trong báo cáo xuất tệp.
 *
 * @param heading   tiêu đề khối ({@code null} = không in tiêu đề)
 * @param columns   định nghĩa cột
 * @param rows      các dòng dữ liệu
 * @param totalsRow dòng tổng ({@code null} = không có)
 */
public record ReportSection(
        String heading,
        List<ReportColumn> columns,
        List<List<ReportCell>> rows,
        List<ReportCell> totalsRow
) {
    public ReportSection {
        columns = columns != null ? List.copyOf(columns) : List.of();
        rows = rows != null ? List.copyOf(rows) : List.of();
    }

    public boolean hasTotals() {
        return totalsRow != null && !totalsRow.isEmpty();
    }
}