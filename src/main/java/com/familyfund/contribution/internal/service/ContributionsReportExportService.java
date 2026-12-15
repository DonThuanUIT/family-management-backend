package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.internal.dto.response.ContributionReportRow;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;
import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.ContributionsReportSummary;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.export.TabularReportExporter;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Renders the contributions report (US-68) as Excel, CSV or PDF.
 *
 * <p>Reuses what the project already ships — Apache POI (US-42 export), commons-csv and OpenPDF (US-49 receipts) — so
 * no dependency was added. The same header block (title + applied filters) and the same column projection feed all
 * three formats, which keeps the files consistent with the JSON report and with each other.</p>
 */
@Slf4j
@Service
public class ContributionsReportExportService {

    public static final String FORMAT_XLSX = "xlsx";
    public static final String FORMAT_CSV = "csv";
    public static final String FORMAT_PDF = "pdf";

    public static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final String CSV_CONTENT_TYPE = "text/csv; charset=UTF-8";
    public static final String PDF_CONTENT_TYPE = "application/pdf";

    private static final ZoneId CLAN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_TIME_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(CLAN_ZONE);
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(CLAN_ZONE);
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm").withZone(CLAN_ZONE);
    private static final DateTimeFormatter STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(CLAN_ZONE);

    /** Placeholder for cells a row does not fill (cash rows have no item, in-kind rows have no cash amount). */
    private static final String EMPTY_CELL = "—";

    /** Column headers shared by the three formats (order is asserted by the tests). */
    static final String[] HEADERS = {
            "STT", "Mã phiếu", "Ngày đóng góp", "Người dâng cúng", "Chi/Nhánh", "Sự kiện", "Loại",
            "Tiền mặt (đ)", "Hình thức", "Hiện vật", "Số lượng", "ĐVT", "Giá trị quy đổi (đ)",
            "Tình trạng hiện vật", "Tổng tiền (đ)"
    };

    /**
     * Shorter headers for the PDF, where 15 columns must fit an A4 landscape page: the long Excel/CSV labels wrap
     * mid-word ("ST|T", "AddedToCom|monAssets") and make the printed report unreadable.
     */
    private static final String[] PDF_HEADERS = {
            "STT", "Mã phiếu", "Ngày", "Người dâng cúng", "Chi", "Sự kiện", "Loại",
            "Tiền mặt", "H.thức", "Hiện vật", "SL", "ĐVT", "Quy đổi", "T.tình", "Tổng tiền"
    };

    /** Human-readable in-kind states for the printed PDF (the Excel/CSV files keep the machine value). */
    private static final java.util.Map<String, String> PDF_STATUS_LABELS = java.util.Map.of(
            "Pending", "Chờ xử lý",
            "Consumed", "Đã dùng",
            "Returned", "Đã trả lại",
            "AddedToCommonAssets", "Nhập tài sản chung"
    );

    /**
     * @param report response of the report service, carrying every row of the filtered set
     * @param format {@code xlsx} | {@code csv} | {@code pdf} (case-insensitive, default {@code xlsx})
     * @return file bytes + suggested filename + MIME type
     * @throws BadRequestException for an unsupported format
     */
    public ContributionsReportExportFile export(ContributionsReportResponse report, String format) {
        String normalized = normalizeFormat(format);
        String filename = "bao-cao-dong-gop-" + STAMP_FMT.format(Instant.now()) + "." + normalized;
        byte[] content = switch (normalized) {
            case FORMAT_CSV -> toCsv(report);
            case FORMAT_PDF -> toPdf(report);
            default -> toExcel(report);
        };
        return new ContributionsReportExportFile(content, filename, contentTypeOf(normalized));
    }

    /** @return the normalised format; throws 400 when unsupported. */
    public static String normalizeFormat(String format) {
        String value = (format == null || format.isBlank()) ? FORMAT_XLSX : format.trim().toLowerCase(Locale.ROOT);
        if (!FORMAT_XLSX.equals(value) && !FORMAT_CSV.equals(value) && !FORMAT_PDF.equals(value)) {
            throw new BadRequestException("Định dạng xuất không hợp lệ: '" + format
                    + "'. Chỉ chấp nhận: xlsx, csv, pdf");
        }
        return value;
    }

    public static String contentTypeOf(String format) {
        return switch (format) {
            case FORMAT_CSV -> CSV_CONTENT_TYPE;
            case FORMAT_PDF -> PDF_CONTENT_TYPE;
            default -> XLSX_CONTENT_TYPE;
        };
    }

    // ------------------------------------------------------------------ CSV

    private byte[] toCsv(ContributionsReportResponse report) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            // UTF-8 BOM so Excel on Windows opens Vietnamese text correctly (same choice as the US-42 export).
            writer.write('\uFEFF');
            try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT.builder().build())) {
                printer.printRecord("BÁO CÁO DANH SÁCH ĐÓNG GÓP DÒNG HỌ");
                printer.printRecord(TabularReportExporter.sanitizeFormula(describeFilters(report)));
                printer.printRecord("Xuất lúc:", DATE_TIME_FMT.format(report.generatedAt()));
                printer.printRecord();
                printer.printRecord((Object[]) HEADERS);
                int index = 1;
                for (ContributionReportRow row : report.rows()) {
                    printer.printRecord(csvRow(index++, row));
                }
                printer.printRecord();
                printer.printRecord("Tổng cộng", "", "", "", "", "", "",
                        money(report.summary().cashTotal()), "", "", "", "", money(report.summary().inKindTotal()),
                        "", money(report.summary().grandTotal()));
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot render the contributions report as CSV", ex);
        }
    }

    private Object[] csvRow(int index, ContributionReportRow row) {
        return new Object[]{
                index,
                TabularReportExporter.sanitizeFormula(row.contributionId()),
                row.contributionDate() != null ? DATE_TIME_FMT.format(row.contributionDate()) : "",
                TabularReportExporter.sanitizeFormula(row.memberFullName()),
                TabularReportExporter.sanitizeFormula(row.branchName()),
                TabularReportExporter.sanitizeFormula(row.eventName()),
                row.contributionType() != null ? row.contributionType().name() : "",
                money(row.cashAmount()),
                TabularReportExporter.sanitizeFormula(row.paymentMethod()),
                TabularReportExporter.sanitizeFormula(row.itemName()),
                number(row.quantity()),
                TabularReportExporter.sanitizeFormula(row.unit()),
                money(row.convertedMonetaryValue()),
                TabularReportExporter.sanitizeFormula(row.inKindStatus()),
                money(row.totalMonetaryValue())
        };
    }

    // ------------------------------------------------------------------ XLSX

    private byte[] toExcel(ContributionsReportResponse report) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("DongGop");
            CellStyle titleStyle = style(workbook, true, (short) 14, null, HorizontalAlignment.LEFT);
            CellStyle metaStyle = style(workbook, false, (short) 10, null, HorizontalAlignment.LEFT);
            CellStyle headerStyle = style(workbook, true, (short) 10, IndexedColors.DARK_RED, HorizontalAlignment.CENTER);
            CellStyle totalStyle = style(workbook, true, (short) 10, null, HorizontalAlignment.RIGHT);
            CellStyle moneyStyle = style(workbook, false, (short) 10, null, HorizontalAlignment.RIGHT);

            int rowIndex = 0;
            Row titleRow = sheet.createRow(rowIndex++);
            Cell titleCell = titleRow.createCell(0);
            titleCell.setCellValue("BÁO CÁO DANH SÁCH ĐÓNG GÓP DÒNG HỌ");
            titleCell.setCellStyle(titleStyle);
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, HEADERS.length - 1));

            Row metaRow = sheet.createRow(rowIndex++);
            Cell metaCell = metaRow.createCell(0);
            metaCell.setCellValue(TabularReportExporter.sanitizeFormula(
                    describeFilters(report) + " • Xuất lúc " + DATE_TIME_FMT.format(report.generatedAt())));
            metaCell.setCellStyle(metaStyle);
            sheet.addMergedRegion(new CellRangeAddress(1, 1, 0, HEADERS.length - 1));

            rowIndex++;

            Row headerRow = sheet.createRow(rowIndex++);
            for (int c = 0; c < HEADERS.length; c++) {
                Cell cell = headerRow.createCell(c);
                cell.setCellValue(HEADERS[c]);
                cell.setCellStyle(headerStyle);
            }

            int index = 1;
            for (ContributionReportRow row : report.rows()) {
                Row dataRow = sheet.createRow(rowIndex++);
                writeCell(dataRow, 0, index++, null);
                writeCell(dataRow, 1, row.contributionId(), null);
                writeCell(dataRow, 2, row.contributionDate() != null ? DATE_TIME_FMT.format(row.contributionDate()) : "", null);
                writeCell(dataRow, 3, row.memberFullName(), null);
                writeCell(dataRow, 4, row.branchName(), null);
                writeCell(dataRow, 5, row.eventName(), null);
                writeCell(dataRow, 6, row.contributionType() != null ? row.contributionType().name() : "", null);
                writeMoney(dataRow, 7, row.cashAmount(), moneyStyle);
                writeCell(dataRow, 8, row.paymentMethod(), null);
                writeCell(dataRow, 9, row.itemName(), null);
                writeCell(dataRow, 10, row.quantity() != null ? number(row.quantity()) : "", null);
                writeCell(dataRow, 11, row.unit(), null);
                writeMoney(dataRow, 12, row.convertedMonetaryValue(), moneyStyle);
                writeCell(dataRow, 13, row.inKindStatus(), null);
                writeMoney(dataRow, 14, row.totalMonetaryValue(), moneyStyle);
            }

            Row totalsRow = sheet.createRow(rowIndex);
            Cell label = totalsRow.createCell(0);
            label.setCellValue("TỔNG CỘNG");
            label.setCellStyle(totalStyle);
            sheet.addMergedRegion(new CellRangeAddress(rowIndex, rowIndex, 0, 6));
            Cell cashTotal = totalsRow.createCell(7);
            cashTotal.setCellValue(doubleValue(report.summary().cashTotal()));
            cashTotal.setCellStyle(totalStyle);
            Cell inKindTotal = totalsRow.createCell(12);
            inKindTotal.setCellValue(doubleValue(report.summary().inKindTotal()));
            inKindTotal.setCellStyle(totalStyle);
            Cell grandTotal = totalsRow.createCell(14);
            grandTotal.setCellValue(doubleValue(report.summary().grandTotal()));
            grandTotal.setCellStyle(totalStyle);

            for (int c = 0; c < HEADERS.length; c++) {
                sheet.autoSizeColumn(c);
            }
            sheet.createFreezePane(0, 4);

            workbook.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot render the contributions report as XLSX", ex);
        }
    }

    private CellStyle style(Workbook workbook, boolean bold, short size, IndexedColors background,
                            HorizontalAlignment alignment) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(bold);
        font.setFontHeightInPoints(size);
        if (background != null) {
            font.setColor(IndexedColors.WHITE.getIndex());
            style.setFillForegroundColor(background.getIndex());
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        style.setFont(font);
        style.setAlignment(alignment);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        return style;
    }

    private void writeCell(Row row, int column, Object value, CellStyle style) {
        Cell cell = row.createCell(column);
        if (value instanceof Number number) {
            cell.setCellValue(number.doubleValue());
        } else {
            cell.setCellValue(value == null ? "" : TabularReportExporter.sanitizeFormula(String.valueOf(value)));
        }
        if (style != null) {
            cell.setCellStyle(style);
        }
    }

    private void writeMoney(Row row, int column, BigDecimal value, CellStyle style) {
        Cell cell = row.createCell(column);
        if (value != null) {
            cell.setCellValue(value.doubleValue());
        }
        cell.setCellStyle(style);
    }

    // ------------------------------------------------------------------ PDF

    private byte[] toPdf(ContributionsReportResponse report) {
        Document document = new Document(PageSize.A4.rotate(), 24, 24, 24, 24);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfWriter.getInstance(document, out);
            document.open();

            com.lowagie.text.Font titleFont =
                    new com.lowagie.text.Font(baseFont(), 15, com.lowagie.text.Font.BOLD, new Color(84, 67, 62));
            com.lowagie.text.Font metaFont =
                    new com.lowagie.text.Font(baseFont(), 9, com.lowagie.text.Font.NORMAL, Color.DARK_GRAY);
            com.lowagie.text.Font headerFont =
                    new com.lowagie.text.Font(baseFont(), 8, com.lowagie.text.Font.BOLD, Color.WHITE);
            com.lowagie.text.Font cellFont =
                    new com.lowagie.text.Font(baseFont(), 8, com.lowagie.text.Font.NORMAL, Color.BLACK);

            document.add(new Paragraph("BÁO CÁO DANH SÁCH ĐÓNG GÓP DÒNG HỌ", titleFont));
            document.add(new Paragraph(describeFilters(report) + " • Xuất lúc "
                    + DATE_TIME_FMT.format(report.generatedAt()), metaFont));
            document.add(new Paragraph(" ", metaFont));

            PdfPTable table = new PdfPTable(PDF_HEADERS.length);
            table.setWidthPercentage(100);
            table.setWidths(new float[]{5, 11, 11, 16, 8, 13, 6, 10, 8, 16, 5, 6, 10, 12, 11});
            table.setHeaderRows(1);
            for (String header : PDF_HEADERS) {
                PdfPCell cell = new PdfPCell(new Phrase(header, headerFont));
                cell.setBackgroundColor(new Color(92, 58, 44));
                cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                cell.setPadding(4);
                table.addCell(cell);
            }

            int index = 1;
            for (ContributionReportRow row : report.rows()) {
                addCell(table, String.valueOf(index++), cellFont, Element.ALIGN_CENTER);
                addCell(table, row.contributionId(), cellFont, Element.ALIGN_LEFT);
                addCell(table, row.contributionDate() != null
                                ? DATE_FMT.format(row.contributionDate()) + "\n" + TIME_FMT.format(row.contributionDate())
                                : EMPTY_CELL,
                        cellFont, Element.ALIGN_CENTER);
                addCell(table, row.memberFullName(), cellFont, Element.ALIGN_LEFT);
                addCell(table, row.branchName(), cellFont, Element.ALIGN_LEFT);
                addCell(table, row.eventName(), cellFont, Element.ALIGN_LEFT);
                addCell(table, row.contributionType() != null ? row.contributionType().name() : EMPTY_CELL,
                        cellFont, Element.ALIGN_CENTER);
                addCell(table, money(row.cashAmount()), cellFont, Element.ALIGN_RIGHT);
                addCell(table, row.paymentMethod(), cellFont, Element.ALIGN_CENTER);
                addCell(table, row.itemName(), cellFont, Element.ALIGN_LEFT);
                addCell(table, row.quantity() != null ? number(row.quantity()) : EMPTY_CELL, cellFont, Element.ALIGN_RIGHT);
                addCell(table, row.unit(), cellFont, Element.ALIGN_CENTER);
                addCell(table, money(row.convertedMonetaryValue()), cellFont, Element.ALIGN_RIGHT);
                addCell(table, pdfStatus(row.inKindStatus()), cellFont, Element.ALIGN_CENTER);
                addCell(table, money(row.totalMonetaryValue()), cellFont, Element.ALIGN_RIGHT);
            }
            document.add(table);

            ContributionsReportSummary summary = report.summary();
            document.add(new Paragraph(" ", metaFont));
            document.add(new Paragraph(String.format(
                    "Tổng cộng: %d phiếu (tiền mặt %d — hiện vật %d) • Tiền mặt: %s đ • Hiện vật: %s đ • TỔNG: %s đ",
                    summary.contributionCount(), summary.cashCount(), summary.inKindCount(),
                    money(summary.cashTotal()), money(summary.inKindTotal()), money(summary.grandTotal())),
                    new com.lowagie.text.Font(baseFont(), 10, com.lowagie.text.Font.BOLD, Color.BLACK)));

            document.close();
            return out.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot render the contributions report as PDF", ex);
        }
    }

    private void addCell(PdfPTable table, String value, com.lowagie.text.Font font, int alignment) {
        PdfPCell cell = new PdfPCell(new Phrase(value == null || value.isBlank() ? EMPTY_CELL : value, font));
        cell.setHorizontalAlignment(alignment);
        cell.setPadding(3);
        table.addCell(cell);
    }

    private String pdfStatus(String status) {
        if (status == null || status.isBlank()) {
            return EMPTY_CELL;
        }
        return PDF_STATUS_LABELS.getOrDefault(status, status);
    }

    private BaseFont baseFont() throws Exception {
        String[] candidates = {
                "C:\\Windows\\Fonts\\arial.ttf",
                "C:\\Windows\\Fonts\\times.ttf",
                "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/TTF/DejaVuSans.ttf",
                "/Library/Fonts/Arial.ttf"
        };
        for (String path : candidates) {
            try {
                if (new File(path).exists()) {
                    return BaseFont.createFont(path, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
                }
            } catch (Exception ex) {
                log.debug("Could not load PDF font from {}: {}", path, ex.getMessage());
            }
        }
        return BaseFont.createFont(BaseFont.HELVETICA, BaseFont.CP1252, BaseFont.NOT_EMBEDDED);
    }

    // ------------------------------------------------------------------ helpers

    private String describeFilters(ContributionsReportResponse report) {
        ContributionsReportResponse.ReportFilters filters = report.filters();
        StringBuilder sb = new StringBuilder("Phạm vi: ")
                .append(filters.eventId() != null ? "sự kiện " + filters.eventId() : "toàn dòng họ");
        if (filters.from() != null || filters.to() != null) {
            sb.append(" • Thời gian: ")
                    .append(filters.from() != null ? filters.from().toString() : "…")
                    .append(" → ")
                    .append(filters.to() != null ? filters.to().toString() : "…");
        }
        if (filters.type() != null) {
            sb.append(" • Loại: ").append(filters.type());
        }
        if (filters.branchId() != null) {
            sb.append(" • Chi: ").append(filters.branchId());
        }
        return sb.toString();
    }

    private static String money(BigDecimal value) {
        return value == null ? "" : new DecimalFormat("#,##0").format(value);
    }

    private static String number(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    private static double doubleValue(BigDecimal value) {
        return value == null ? 0d : value.doubleValue();
    }
}
