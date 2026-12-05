package com.familyfund.event.internal.service;

import com.familyfund.core.export.TabularReportExporter;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse.ActualExpenseItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests of {@link EventTransparencyExportService} (US-14): bản tải/in phải chứa đúng số liệu của báo cáo minh bạch —
 * tổng thu, chi tiết từng khoản chi và thặng dư/thâm hụt — chứ không chỉ "không ném lỗi".
 */
@Tag("unit")
class EventTransparencyExportServiceTest {

    private final EventTransparencyExportService service =
            new EventTransparencyExportService(new TabularReportExporter());

    private EventTransparencyReportResponse report() {
        ActualExpenseItem first = new ActualExpenseItem(
                "STL_001", "ADV_001", "TSK_001", "Mua hương nến", "MEM_0002", "Lê Văn Hùng",
                new BigDecimal("2500000"), new BigDecimal("2000000"), new BigDecimal("-500000"),
                "Settled", "Hóa đơn chợ", "https://example.invalid/inv-1.pdf",
                Instant.parse("2026-03-11T09:40:00Z"));
        ActualExpenseItem second = new ActualExpenseItem(
                "STL_002", "ADV_002", "TSK_002", "Thuê mâm cỗ", "MEM_0003", "Lê Thị Mai",
                new BigDecimal("3000000"), new BigDecimal("3000000"), new BigDecimal("0"),
                "Valid", null, null,
                Instant.parse("2026-03-12T10:00:00Z"));

        return new EventTransparencyReportResponse(
                "EVT_TET", "Giỗ Tổ 2026", "CLAN_69", EventStatus.Ongoing,
                Instant.parse("2026-03-15T01:00:00Z"), "Từ đường",
                new BigDecimal("10000000"), null,
                true, false,
                new BigDecimal("5000000"), new BigDecimal("3600000"), new BigDecimal("1400000"), 3,
                new BigDecimal("3500000"), 1,
                new BigDecimal("8500000"),
                new BigDecimal("5000000"), 2,
                new BigDecimal("1200000"), 1,
                new BigDecimal("0"), "BALANCED",
                new BigDecimal("3500000"), "SURPLUS", true, false,
                List.of(first, second),
                Instant.parse("2026-03-12T10:30:00Z"));
    }

    @Test
    @DisplayName("csv: carries the event header, the revenue summary and every settled expense")
    void exportsCsv() {
        String csv = new String(service.export(report(), "csv").content(), StandardCharsets.UTF_8);

        assertThat(csv)
                .contains("BÁO CÁO MINH BẠCH THU CHI SỰ KIỆN")
                .contains("Sự kiện: Giỗ Tổ 2026 (EVT_TET)")
                .contains("TỔNG HỢP THU CHI")
                .contains("Tổng thu tiền mặt")
                .contains("5,000,000")
                .contains("Tổng quy đổi hiện vật")
                .contains("3,500,000")
                .contains("TỔNG THU")
                .contains("8,500,000")
                .contains("CHI TIẾT CÁC KHOẢN CHI ĐÃ TẤT TOÁN")
                .contains("Mua hương nến")
                .contains("2,000,000")
                .contains("TỔNG CỘNG")
                .contains("5,000,000")
                .contains("SURPLUS");
    }

    @Test
    @DisplayName("xlsx: valid workbook with the summary block and the expense table")
    void exportsExcel() throws Exception {
        byte[] content = service.export(report(), "xlsx").content();

        assertThat(new String(content, 0, 2, StandardCharsets.US_ASCII)).isEqualTo("PK");
        try (org.apache.poi.ss.usermodel.Workbook workbook =
                     new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(content))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue())
                    .isEqualTo("BÁO CÁO MINH BẠCH THU CHI SỰ KIỆN");
            boolean hasExpenseHeading = false;
            boolean hasExpenseRow = false;
            boolean hasSummaryHeading = false;
            for (int i = 0; i < sheet.getLastRowNum(); i++) {
                var row = sheet.getRow(i);
                if (row == null || row.getCell(0) == null) {
                    continue;
                }
                for (var cell : row) {
                    String value = cell.toString();
                    if (value == null) {
                        continue;
                    }
                    hasSummaryHeading |= value.equals("TỔNG HỢP THU CHI");
                    hasExpenseHeading |= value.equals("CHI TIẾT CÁC KHOẢN CHI ĐÃ TẤT TOÁN");
                    hasExpenseRow |= value.contains("Mua hương nến");
                }
            }
            assertThat(hasSummaryHeading).isTrue();
            assertThat(hasExpenseHeading).isTrue();
            assertThat(hasExpenseRow).isTrue();
        }
    }

    @Test
    @DisplayName("pdf: a real PDF document")
    void exportsPdf() {
        byte[] content = service.export(report(), "pdf").content();

        assertThat(new String(content, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        assertThat(content.length).isGreaterThan(1000);
    }

    @Test
    @DisplayName("an event without settled expenses still produces a readable file")
    void exportsReportWithoutExpenses() {
        EventTransparencyReportResponse empty = new EventTransparencyReportResponse(
                "EVT_EMPTY", "Sự kiện mới", "CLAN_69", EventStatus.Draft,
                Instant.parse("2026-05-01T01:00:00Z"), null,
                null, null, true, false,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0,
                BigDecimal.ZERO, 0, BigDecimal.ZERO,
                BigDecimal.ZERO, 0, BigDecimal.ZERO, 0,
                BigDecimal.ZERO, "BALANCED", BigDecimal.ZERO, "BALANCED", false, false,
                List.of(), Instant.parse("2026-03-12T10:30:00Z"));

        String csv = new String(service.export(empty, "csv").content(), StandardCharsets.UTF_8);

        assertThat(csv).contains("BÁO CÁO MINH BẠCH THU CHI SỰ KIỆN").contains("TỔNG HỢP THU CHI");
        assertThat(service.export(empty, "xlsx").content()).isNotEmpty();
    }
}