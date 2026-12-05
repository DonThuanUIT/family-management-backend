package com.familyfund.core.export;

/**
 * Kiểu dữ liệu của một ô trong báo cáo xuất tệp — quyết định cách định dạng và căn lề (US-14, US-69).
 */
public enum CellKind {
    /** Chuỗi văn bản, căn trái. */
    TEXT,
    /** Số tiền (đ), định dạng {@code #,##0}, căn phải. */
    MONEY,
    /** Số đếm hoặc số lượng, căn phải. */
    NUMBER,
    /** Phần trăm, hiển thị 2 chữ số thập phân, căn phải. */
    PERCENT
}