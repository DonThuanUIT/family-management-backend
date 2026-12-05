package com.familyfund.core.export;

/**
 * Một cột của báo cáo xuất tệp.
 *
 * @param header tiêu đề cột (tiếng Việt, in ra ở cả ba định dạng)
 * @param weight độ rộng tương đối — dùng cho PDF, Excel tự canh theo nội dung
 * @param kind   kiểu giá trị mặc định của cột (căn lề + định dạng)
 */
public record ReportColumn(String header, float weight, CellKind kind) {

    public ReportColumn(String header) {
        this(header, 10f, CellKind.TEXT);
    }
}