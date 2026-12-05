package com.familyfund.core.export;

import java.math.BigDecimal;

/**
 * Một ô của báo cáo xuất tệp: giá trị gốc + kiểu, để Excel giữ được số thật còn CSV/PDF in theo định dạng người đọc.
 *
 * @param value giá trị gốc ({@link String}, {@link Number}, {@link BigDecimal} hoặc {@code null})
 * @param kind  kiểu hiển thị
 */
public record ReportCell(Object value, CellKind kind) {

    public static ReportCell text(Object value) {
        return new ReportCell(value, CellKind.TEXT);
    }

    public static ReportCell money(BigDecimal value) {
        return new ReportCell(value, CellKind.MONEY);
    }

    public static ReportCell number(Number value) {
        return new ReportCell(value, CellKind.NUMBER);
    }

    public static ReportCell percent(BigDecimal value) {
        return new ReportCell(value, CellKind.PERCENT);
    }

    /** Ô trống, dùng cho các cột không áp dụng với dòng hiện tại. */
    public static ReportCell empty() {
        return new ReportCell(null, CellKind.TEXT);
    }

    public Object valueOrEmpty() {
        return value != null ? value : "";
    }
}