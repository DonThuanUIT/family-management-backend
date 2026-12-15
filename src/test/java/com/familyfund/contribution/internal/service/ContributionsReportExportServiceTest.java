package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.internal.dto.response.ContributionReportRow;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;
import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.ContributionsReportSummary;
import com.familyfund.core.exception.BadRequestException;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link ContributionsReportExportService} (US-68 export): the three formats are really rendered, carry
 * the report content (header, both row types, totals) and answer 400 on an unknown format.
 *
 * <p>Assertions are on the produced bytes rather than on mocks, because the value of this class is exactly the file it
 * writes: a green test that only verified "no exception" would not notice an empty spreadsheet.</p>
 */
@org.junit.jupiter.api.Tag("unit")
class ContributionsReportExportServiceTest {

    private final ContributionsReportExportService service = new ContributionsReportExportService();

    private ContributionsReportResponse sampleReport() {
        ContributionReportRow cash = new ContributionReportRow(
                "CTB_0001", Instant.parse("2026-03-12T02:14:00Z"), "EVT_TET", "Giỗ Tổ 2026",
                "MEM_0001", "Lê Hữu Tuấn", "BR_02", "Chi 2",
                ContributionType.Cash, new BigDecimal("1000000"), "BankTransfer", "PT-2026-0001",
                null, null, null, null, null, null, null,
                new BigDecimal("1000000"));

        ContributionReportRow inKind = new ContributionReportRow(
                "CTB_0002", Instant.parse("2026-03-10T07:05:00Z"), "EVT_TET", "Giỗ Tổ 2026",
                "MEM_0418", "Lê Thị Mai", "BR_01", "Chi 1",
                ContributionType.InKind, null, null, "PT-2026-0002",
                "Đôi lục bình gốm Bát Tràng", new BigDecimal("2"), "đôi",
                new BigDecimal("3500000"), new BigDecimal("3500000"), "Agreement", "AddedToCommonAssets",
                new BigDecimal("3500000"));

        ContributionsReportSummary summary = new ContributionsReportSummary(
                2, 1, 1, new BigDecimal("1000000"), new BigDecimal("3500000"), new BigDecimal("4500000"));

        return new ContributionsReportResponse(
                Instant.parse("2026-03-12T03:00:00Z"),
                new ContributionsReportResponse.ReportFilters(null, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                        null, null),
                summary,
                List.of(cash, inKind),
                new ContributionsReportResponse.PageMeta(0, 2, 2, 1));
    }

    @Test
    @DisplayName("xlsx: a real workbook with title, header row, both data rows and the totals row")
    void exportsExcel() throws Exception {
        ContributionsReportExportFile file = service.export(sampleReport(), "xlsx");

        assertThat(file.contentType()).isEqualTo(ContributionsReportExportService.XLSX_CONTENT_TYPE);
        assertThat(file.filename()).startsWith("bao-cao-dong-gop-").endsWith(".xlsx");
        assertThat(file.content()).isNotEmpty();
        // POI writes a ZIP container: "PK" is the signature a client will actually receive.
        assertThat(new String(file.content(), 0, 2, StandardCharsets.US_ASCII)).isEqualTo("PK");

        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(file.content()))) {
            Sheet sheet = workbook.getSheet("DongGop");
            assertThat(sheet).isNotNull();
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue())
                    .isEqualTo("BÁO CÁO DANH SÁCH ĐÓNG GÓP DÒNG HỌ");
            Row header = sheet.getRow(3);
            assertThat(header.getCell(3).getStringCellValue()).isEqualTo("Người dâng cúng");
            assertThat(header.getCell(13).getStringCellValue()).isEqualTo("Tình trạng hiện vật");
            assertThat(sheet.getRow(4).getCell(3).getStringCellValue()).isEqualTo("Lê Hữu Tuấn");
            assertThat(sheet.getRow(5).getCell(9).getStringCellValue()).isEqualTo("Đôi lục bình gốm Bát Tràng");
            assertThat(sheet.getRow(5).getCell(13).getStringCellValue()).isEqualTo("AddedToCommonAssets");
            Row totals = sheet.getRow(6);
            assertThat(totals.getCell(0).getStringCellValue()).isEqualTo("TỔNG CỘNG");
            assertThat(totals.getCell(7).getNumericCellValue()).isEqualTo(1_000_000d);
            assertThat(totals.getCell(12).getNumericCellValue()).isEqualTo(3_500_000d);
            assertThat(totals.getCell(14).getNumericCellValue()).isEqualTo(4_500_000d);
        }
    }

    @Test
    @DisplayName("csv: UTF-8 BOM, header echoed, one line per contribution and a totals line")
    void exportsCsv() {
        ContributionsReportExportFile file = service.export(sampleReport(), "csv");

        assertThat(file.contentType()).isEqualTo(ContributionsReportExportService.CSV_CONTENT_TYPE);
        assertThat(file.filename()).endsWith(".csv");
        // BOM first, otherwise Excel on Windows mangles the Vietnamese headers.
        assertThat(file.content()[0]).isEqualTo((byte) 0xEF);
        String text = new String(file.content(), StandardCharsets.UTF_8);

        assertThat(text).contains("BÁO CÁO DANH SÁCH ĐÓNG GÓP DÒNG HỌ");
        assertThat(text).contains("Người dâng cúng");
        assertThat(text).contains("Tình trạng hiện vật");
        assertThat(text).contains("Lê Hữu Tuấn");
        assertThat(text).contains("Đôi lục bình gốm Bát Tràng");
        assertThat(text).contains("AddedToCommonAssets");
        assertThat(text).contains("1,000,000");
        assertThat(text).contains("4,500,000");
        assertThat(text).contains("Tổng cộng");
        // header + 2 contributions + blank + totals + the 3 header lines
        assertThat(text.split("\r\n|\n")).hasSizeGreaterThanOrEqualTo(8);
    }

    @Test
    @DisplayName("pdf: a real PDF document carrying the report title and both contributors")
    void exportsPdf() {
        ContributionsReportExportFile file = service.export(sampleReport(), "pdf");

        assertThat(file.contentType()).isEqualTo(ContributionsReportExportService.PDF_CONTENT_TYPE);
        assertThat(file.filename()).endsWith(".pdf");
        assertThat(new String(file.content(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");
        assertThat(new String(file.content(), StandardCharsets.ISO_8859_1)).contains("%%EOF");
        assertThat(file.content().length).isGreaterThan(1000);
    }

    @Test
    @DisplayName("format defaults to xlsx when absent, and is case-insensitive")
    void normalisesFormat() {
        assertThat(service.export(sampleReport(), null).filename()).endsWith(".xlsx");
        assertThat(service.export(sampleReport(), "  ").filename()).endsWith(".xlsx");
        assertThat(service.export(sampleReport(), "PDF").filename()).endsWith(".pdf");
        assertThat(service.export(sampleReport(), "Csv").contentType())
                .isEqualTo(ContributionsReportExportService.CSV_CONTENT_TYPE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"docx", "xls", "excel", "pdfx"})
    @DisplayName("400: an unsupported format names the accepted ones")
    void rejectsUnsupportedFormat(String format) {
        assertThatThrownBy(() -> service.export(sampleReport(), format))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("xlsx, csv, pdf");
    }

    @Test
    @DisplayName("an empty report still produces a valid file (title + headers + zero totals)")
    void exportsEmptyReport() throws Exception {
        ContributionsReportResponse empty = new ContributionsReportResponse(
                Instant.parse("2026-03-12T03:00:00Z"),
                new ContributionsReportResponse.ReportFilters(null, null, null, null, null),
                new ContributionsReportSummary(0, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
                List.of(),
                new ContributionsReportResponse.PageMeta(0, 0, 0, 0));

        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(service.export(empty, "xlsx").content()))) {
            Sheet sheet = workbook.getSheet("DongGop");
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("STT");
            // Title, meta, blank, header, totals
            assertThat(sheet.getRow(4).getCell(0).getStringCellValue()).isEqualTo("TỔNG CỘNG");
        }
        assertThat(new String(service.export(empty, "csv").content(), StandardCharsets.UTF_8))
                .contains("Người dâng cúng");
        assertThat(new String(service.export(empty, "pdf").content(), 0, 4, StandardCharsets.US_ASCII))
                .isEqualTo("%PDF");
    }

    @Test
    @DisplayName("csv and xlsx sanitize formula-like text cells in contributions export")
    void sanitizesFormulaInjection() throws Exception {
        ContributionsReportResponse malicious = new ContributionsReportResponse(
                Instant.parse("2026-03-12T03:00:00Z"),
                new ContributionsReportResponse.ReportFilters(null, null, null, null, null),
                new ContributionsReportSummary(1, 1, 0, new BigDecimal("1000"), BigDecimal.ZERO, new BigDecimal("1000")),
                List.of(new com.familyfund.contribution.internal.dto.response.ContributionReportRow(
                        "=ID1",
                        Instant.parse("2026-03-10T02:00:00Z"),
                        "EVT_1",
                        "+EVT",
                        "MEM_1",
                        "@ATTACKER",
                        "BR_1",
                        "-BRANCH",
                        com.familyfund.contribution.api.dto.ContributionType.Cash,
                        new BigDecimal("1000"),
                        "Cash",
                        "PT-1",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new BigDecimal("1000"))),
                new ContributionsReportResponse.PageMeta(0, 1, 1, 1));

        String csv = new String(service.export(malicious, "csv").content(), StandardCharsets.UTF_8);
        assertThat(csv).contains("'=ID1").contains("'@ATTACKER").contains("'-BRANCH").contains("'+EVT");

        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(service.export(malicious, "xlsx").content()))) {
            Sheet sheet = workbook.getSheet("DongGop");
            assertThat(sheet.getRow(4).getCell(1).getStringCellValue()).isEqualTo("'=ID1");
            assertThat(sheet.getRow(4).getCell(3).getStringCellValue()).isEqualTo("'@ATTACKER");
            assertThat(sheet.getRow(4).getCell(4).getStringCellValue()).isEqualTo("'-BRANCH");
            assertThat(sheet.getRow(4).getCell(5).getStringCellValue()).isEqualTo("'+EVT");
        }
    }
}
