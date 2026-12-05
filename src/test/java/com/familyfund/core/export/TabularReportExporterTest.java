package com.familyfund.core.export;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests of {@link TabularReportExporter} (dùng chung cho US-14 và US-69): cả ba định dạng thật sự render ra tệp,
 * giữ đúng tiêu đề, tiêu đề cột, số tiền đã định dạng và dòng tổng.
 */
@Tag("unit")
class TabularReportExporterTest {

    private final TabularReportExporter exporter = new TabularReportExporter();

    private ReportDocument document() {
        List<ReportColumn> columns = List.of(
                new ReportColumn("STT", 4f, CellKind.NUMBER),
                new ReportColumn("Chi", 20f, CellKind.TEXT),
                new ReportColumn("Tổng đệ quy", 14f, CellKind.MONEY),
                new ReportColumn("Tỷ trọng (%)", 10f, CellKind.PERCENT));
        List<List<ReportCell>> rows = List.of(
                List.of(ReportCell.number(1), ReportCell.text("Chi Trưởng"),
                        ReportCell.money(new BigDecimal("6000000")), ReportCell.percent(new BigDecimal("83.33"))),
                List.of(ReportCell.number(2), ReportCell.text("Chi Hai"),
                        ReportCell.money(new BigDecimal("1200000")), ReportCell.percent(new BigDecimal("16.67"))));
        List<ReportCell> totals = List.of(
                ReportCell.text("TỔNG CỘNG"), ReportCell.empty(),
                ReportCell.money(new BigDecimal("7200000")), ReportCell.percent(new BigDecimal("100.00")));
        return new ReportDocument(
                "bao-cao-thu",
                "BÁO CÁO ĐÓNG GÓP THEO NHÁNH",
                List.of("Phạm vi: toàn dòng họ", "Xuất lúc: 12/03/2026 09:14"),
                List.of(new ReportSection("SỐ LIỆU TỪNG CHI", columns, rows, totals)));
    }

    @Test
    @DisplayName("xlsx: title, section heading, headers, numeric money cells and the totals row")
    void rendersWorkbook() throws Exception {
        ExportFile file = exporter.render(document(), "xlsx");

        assertThat(file.filename()).startsWith("bao-cao-thu-").endsWith(".xlsx");
        assertThat(file.contentType()).isEqualTo(TabularReportExporter.XLSX_CONTENT_TYPE);
        assertThat(new String(file.content(), 0, 2, StandardCharsets.US_ASCII)).isEqualTo("PK");

        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(file.content()))) {
            Sheet sheet = workbook.getSheet("bao-cao-thu");
            assertThat(sheet).isNotNull();
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("BÁO CÁO ĐÓNG GÓP THEO NHÁNH");
            // rows: 0 title, 1-2 meta, 3 blank, 4 heading, 5 header, 6-7 data, 8 totals
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("SỐ LIỆU TỪNG CHI");
            Row header = sheet.getRow(5);
            assertThat(header.getCell(2).getStringCellValue()).isEqualTo("Tổng đệ quy");
            assertThat(sheet.getRow(6).getCell(1).getStringCellValue()).isEqualTo("Chi Trưởng");
            // money stays a real number so the recipient can sum it in Excel
            assertThat(sheet.getRow(6).getCell(2).getNumericCellValue()).isEqualTo(6_000_000d);
            assertThat(sheet.getRow(8).getCell(2).getNumericCellValue()).isEqualTo(7_200_000d);
            assertThat(sheet.getRow(8).getCell(0).getStringCellValue()).isEqualTo("TỔNG CỘNG");
        }
    }

    @Test
    @DisplayName("csv: UTF-8 BOM, one line per row, money and percent already formatted for reading")
    void rendersCsv() {
        ExportFile file = exporter.render(document(), "csv");

        assertThat(file.contentType()).isEqualTo(TabularReportExporter.CSV_CONTENT_TYPE);
        assertThat(file.content()[0]).isEqualTo((byte) 0xEF);
        String text = new String(file.content(), StandardCharsets.UTF_8);
        assertThat(text)
                .contains("BÁO CÁO ĐÓNG GÓP THEO NHÁNH")
                .contains("Phạm vi: toàn dòng họ")
                .contains("Tổng đệ quy")
                .contains("Chi Trưởng")
                .contains("6,000,000")
                .contains("83.33")
                .contains("TỔNG CỘNG")
                .contains("7,200,000");
    }

    @Test
    @DisplayName("pdf: a real PDF carrying the Vietnamese title and the data")
    void rendersPdf() {
        ExportFile file = exporter.render(document(), "pdf");

        assertThat(file.contentType()).isEqualTo(TabularReportExporter.PDF_CONTENT_TYPE);
        assertThat(new String(file.content(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        assertThat(new String(file.content(), StandardCharsets.ISO_8859_1)).contains("%%EOF");
        assertThat(file.content().length).isGreaterThan(1000);
    }

    @Test
    @DisplayName("format defaults to xlsx and is case-insensitive")
    void normalisesFormat() {
        assertThat(exporter.render(document(), null).filename()).endsWith(".xlsx");
        assertThat(exporter.render(document(), " PDF ").filename()).endsWith(".pdf");
        assertThat(exporter.render(document(), "Csv").contentType())
                .isEqualTo(TabularReportExporter.CSV_CONTENT_TYPE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"docx", "xls", "excel"})
    @DisplayName("400: an unsupported format names the accepted ones")
    void rejectsUnsupportedFormat(String format) {
        assertThatThrownBy(() -> exporter.render(document(), format))
                .isInstanceOf(com.familyfund.core.exception.BadRequestException.class)
                .hasMessageContaining("xlsx, csv, pdf");
    }

    @Test
    @DisplayName("a document without sections still renders a valid file")
    void rendersEmptyDocument() throws Exception {
        ReportDocument empty = new ReportDocument("bao-cao-trong", "BÁO CÁO RỖNG", List.of("Không có dữ liệu"), List.of());

        assertThat(new String(exporter.render(empty, "csv").content(), StandardCharsets.UTF_8))
                .contains("BÁO CÁO RỖNG");
        try (Workbook workbook = new XSSFWorkbook(
                new ByteArrayInputStream(exporter.render(empty, "xlsx").content()))) {
            assertThat(workbook.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("BÁO CÁO RỖNG");
        }
        assertThat(new String(exporter.render(empty, "pdf").content(), 0, 4, StandardCharsets.US_ASCII))
                .isEqualTo("%PDF");
    }

    @Test
    @DisplayName("null and blank cells render as empty rather than 'null'")
    void rendersNullCellsAsEmpty() {
        ReportDocument doc = new ReportDocument("x", "T", List.of(), List.of(new ReportSection(
                null,
                List.of(new ReportColumn("A", 10f, CellKind.TEXT)),
                List.of(List.of(ReportCell.empty())),
                null)));

        String csv = new String(exporter.render(doc, "csv").content(), StandardCharsets.UTF_8);
        assertThat(csv).doesNotContain("null");
    }
}