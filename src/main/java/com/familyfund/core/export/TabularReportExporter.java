package com.familyfund.core.export;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.i18n.BackendMessageTranslator;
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
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.i18n.LocaleContextHolder;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Render báo cáo dạng bảng ra {@code .xlsx} (Apache POI), {@code .csv} (commons-csv, UTF-8 BOM) hoặc {@code .pdf}
 * (OpenPDF) — dùng chung cho các báo cáo có nút "Xuất Excel / PDF" (US-14, US-69).
 *
 * <p>Ba định dạng dùng chung một mô hình {@link ReportDocument}, nên cột và số liệu không thể lệch nhau giữa các tệp.
 * Không thêm dependency: POI/commons-csv/OpenPDF đã có sẵn trong build (US-42, US-49).</p>
 */
@Slf4j
@Service
public class TabularReportExporter {

    public static final String FORMAT_XLSX = "xlsx";
    public static final String FORMAT_CSV = "csv";
    public static final String FORMAT_PDF = "pdf";

    public static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final String CSV_CONTENT_TYPE = "text/csv; charset=UTF-8";
    public static final String PDF_CONTENT_TYPE = "application/pdf";

    private static final ZoneId CLAN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").withZone(CLAN_ZONE);
    private static final DateTimeFormatter DATE_TIME_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(CLAN_ZONE);

    /** Trần số cột mà PDF còn đọc được trên A4 ngang; vượt ngưỡng này vẫn render nhưng cột sẽ hẹp. */
    private static final int LANDSCAPE_THRESHOLD = 8;

    private final BackendMessageTranslator translator;

    /** No-arg constructor retained for unit tests calling {@code new TabularReportExporter()}. */
    public TabularReportExporter() {
        this(null);
    }

    @Autowired
    public TabularReportExporter(BackendMessageTranslator translator) {
        this.translator = translator;
    }

    /**
     * @param document báo cáo cần render
     * @param format   {@code xlsx} | {@code csv} | {@code pdf} (không phân biệt hoa thường, mặc định {@code xlsx})
     * @return nội dung tệp + tên tệp + MIME type
     * @throws BadRequestException khi định dạng không hỗ trợ
     */
    public ExportFile render(ReportDocument document, String format) {
        String normalized = normalizeFormat(format);
        ReportDocument effective = localizeDocument(document);
        String filename = effective.fileBaseName() + "-" + STAMP_FMT.format(Instant.now()) + "." + normalized;
        byte[] content = switch (normalized) {
            case FORMAT_CSV -> toCsv(effective);
            case FORMAT_PDF -> toPdf(effective);
            default -> toXlsx(effective);
        };
        return new ExportFile(content, filename, contentTypeOf(normalized));
    }

    private ReportDocument localizeDocument(ReportDocument document) {
        if (document == null || translator == null) {
            return document;
        }
        Locale locale = LocaleContextHolder.getLocale();
        if (!translator.isEnglish(locale)) {
            return document;
        }
        String title = translator.translate(document.title(), locale);
        List<String> metaLines = document.metaLines().stream()
                .map(line -> translator.translate(line, locale))
                .toList();
        List<ReportSection> sections = document.sections().stream()
                .map(section -> localizeSection(section, locale))
                .toList();
        return new ReportDocument(document.fileBaseName(), title, metaLines, sections);
    }

    private ReportSection localizeSection(ReportSection section, Locale locale) {
        String heading = section.heading() == null ? null : translator.translate(section.heading(), locale);
        List<ReportColumn> columns = section.columns().stream()
                .map(col -> new ReportColumn(translator.translate(col.header(), locale), col.weight(), col.kind()))
                .toList();
        List<List<ReportCell>> rows = section.rows().stream()
                .map(row -> localizeRow(row, locale))
                .toList();
        List<ReportCell> totals = section.totalsRow() == null
                ? null
                : localizeRow(section.totalsRow(), locale);
        return new ReportSection(heading, columns, rows, totals);
    }

    private List<ReportCell> localizeRow(List<ReportCell> row, Locale locale) {
        return row.stream()
                .map(cell -> {
                    if (cell.kind() == CellKind.TEXT && cell.value() instanceof String text) {
                        return new ReportCell(translator.translate(text, locale), cell.kind());
                    }
                    return cell;
                })
                .toList();
    }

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

    /**
     * Prevents CSV/XLSX formula injection (CWE-1236) by prefixing an apostrophe to string values starting with
     * {@code =}, {@code +}, {@code -}, {@code @}, tab, or carriage return.
     */
    public static String sanitizeFormula(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }

    // ------------------------------------------------------------------ CSV

    public byte[] toCsv(ReportDocument document) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             OutputStreamWriter writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            writer.write('\uFEFF'); // BOM để Excel trên Windows đọc đúng tiếng Việt
            try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT.builder().build())) {
                printer.printRecord(sanitizeFormula(document.title()));
                for (String meta : document.metaLines()) {
                    printer.printRecord(sanitizeFormula(meta));
                }
                for (ReportSection section : document.sections()) {
                    printer.printRecord();
                    if (section.heading() != null) {
                        printer.printRecord(sanitizeFormula(section.heading()));
                    }
                    printer.printRecord(section.columns().stream()
                            .map(ReportColumn::header)
                            .map(TabularReportExporter::sanitizeFormula)
                            .toArray());
                    for (List<ReportCell> row : section.rows()) {
                        printer.printRecord(row.stream().map(this::plain).toArray());
                    }
                    if (section.hasTotals()) {
                        printer.printRecord(section.totalsRow().stream().map(this::plain).toArray());
                    }
                }
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot render the report as CSV", ex);
        }
    }

    // ------------------------------------------------------------------ XLSX

    public byte[] toXlsx(ReportDocument document) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(sheetName(document.fileBaseName()));
            Styles styles = styles(workbook);
            int rowIndex = 0;
            int maxColumns = maxColumns(document);

            Row titleRow = sheet.createRow(rowIndex++);
            Cell titleCell = titleRow.createCell(0);
            titleCell.setCellValue(sanitizeFormula(document.title()));
            titleCell.setCellStyle(styles.title());
            if (maxColumns > 1) {
                sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, maxColumns - 1));
            }
            for (String meta : document.metaLines()) {
                Row metaRow = sheet.createRow(rowIndex++);
                Cell metaCell = metaRow.createCell(0);
                metaCell.setCellValue(sanitizeFormula(meta));
                metaCell.setCellStyle(styles.meta());
                if (maxColumns > 1) {
                    sheet.addMergedRegion(new CellRangeAddress(rowIndex - 1, rowIndex - 1, 0, maxColumns - 1));
                }
            }

            for (ReportSection section : document.sections()) {
                rowIndex++;
                if (section.heading() != null) {
                    Row headingRow = sheet.createRow(rowIndex++);
                    Cell headingCell = headingRow.createCell(0);
                    headingCell.setCellValue(sanitizeFormula(section.heading()));
                    headingCell.setCellStyle(styles.heading());
                    if (maxColumns > 1) {
                        sheet.addMergedRegion(new CellRangeAddress(rowIndex - 1, rowIndex - 1, 0, maxColumns - 1));
                    }
                }
                Row headerRow = sheet.createRow(rowIndex++);
                for (int c = 0; c < section.columns().size(); c++) {
                    Cell cell = headerRow.createCell(c);
                    cell.setCellValue(sanitizeFormula(section.columns().get(c).header()));
                    cell.setCellStyle(styles.header());
                }
                for (List<ReportCell> row : section.rows()) {
                    Row dataRow = sheet.createRow(rowIndex++);
                    writeCells(dataRow, row, styles);
                }
                if (section.hasTotals()) {
                    Row totalsRow = sheet.createRow(rowIndex++);
                    List<ReportCell> cells = section.totalsRow();
                    for (int c = 0; c < cells.size(); c++) {
                        Cell cell = totalsRow.createCell(c);
                        ReportCell value = cells.get(c);
                        if (value.kind() != CellKind.TEXT && value.value() instanceof Number number) {
                            cell.setCellValue(number.doubleValue());
                        } else {
                            cell.setCellValue(sanitizeFormula(string(value)));
                        }
                        cell.setCellStyle(styles.totals(value.kind()));
                    }
                }
            }

            for (int c = 0; c < maxColumns; c++) {
                sheet.autoSizeColumn(c);
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot render the report as XLSX", ex);
        }
    }

    private void writeCells(Row row, List<ReportCell> cells, Styles styles) {
        for (int c = 0; c < cells.size(); c++) {
            ReportCell value = cells.get(c);
            Cell cell = row.createCell(c);
            if (value.kind() != CellKind.TEXT && value.value() instanceof Number number) {
                cell.setCellValue(number.doubleValue());
            } else {
                cell.setCellValue(sanitizeFormula(string(value)));
            }
            cell.setCellStyle(styles.forKind(value.kind()));
        }
    }

    // ------------------------------------------------------------------ PDF

    public byte[] toPdf(ReportDocument document) {
        boolean landscape = maxColumns(document) > LANDSCAPE_THRESHOLD;
        Document pdf = new Document(landscape ? PageSize.A4.rotate() : PageSize.A4, 24, 24, 24, 24);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfWriter.getInstance(pdf, out);
            pdf.open();

            com.lowagie.text.Font titleFont =
                    new com.lowagie.text.Font(baseFont(), 15, com.lowagie.text.Font.BOLD, new Color(84, 67, 62));
            com.lowagie.text.Font metaFont =
                    new com.lowagie.text.Font(baseFont(), 9, com.lowagie.text.Font.NORMAL, Color.DARK_GRAY);
            com.lowagie.text.Font headingFont =
                    new com.lowagie.text.Font(baseFont(), 11, com.lowagie.text.Font.BOLD, new Color(84, 67, 62));
            com.lowagie.text.Font headerFont =
                    new com.lowagie.text.Font(baseFont(), 8, com.lowagie.text.Font.BOLD, Color.WHITE);
            com.lowagie.text.Font cellFont =
                    new com.lowagie.text.Font(baseFont(), 8, com.lowagie.text.Font.NORMAL, Color.BLACK);
            com.lowagie.text.Font totalsFont =
                    new com.lowagie.text.Font(baseFont(), 8, com.lowagie.text.Font.BOLD, Color.BLACK);

            Paragraph title = new Paragraph(document.title(), titleFont);
            title.setSpacingAfter(8f);
            pdf.add(title);
            for (String meta : document.metaLines()) {
                Paragraph metaParagraph = new Paragraph(meta, metaFont);
                metaParagraph.setSpacingAfter(3f);
                pdf.add(metaParagraph);
            }

            for (ReportSection section : document.sections()) {
                if (section.heading() != null) {
                    Paragraph heading = new Paragraph(section.heading(), headingFont);
                    heading.setSpacingBefore(12f);
                    heading.setSpacingAfter(8f);
                    pdf.add(heading);
                }
                if (section.columns().isEmpty()) {
                    continue;
                }
                PdfPTable table = new PdfPTable(section.columns().size());
                table.setWidthPercentage(100);
                table.setSpacingBefore(2f);
                table.setSpacingAfter(10f);
                table.setHeaderRows(1);
                table.setWidths(weights(section.columns()));
                for (ReportColumn column : section.columns()) {
                    PdfPCell cell = new PdfPCell(new Phrase(column.header(), headerFont));
                    cell.setBackgroundColor(new Color(92, 58, 44));
                    cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                    cell.setPadding(4);
                    table.addCell(cell);
                }
                for (List<ReportCell> row : section.rows()) {
                    for (ReportCell value : row) {
                        table.addCell(pdfCell(value, cellFont));
                    }
                }
                if (section.hasTotals()) {
                    for (ReportCell value : section.totalsRow()) {
                        PdfPCell cell = pdfCell(value, totalsFont);
                        cell.setBackgroundColor(new Color(240, 234, 227));
                        table.addCell(cell);
                    }
                }
                pdf.add(table);
            }

            pdf.close();
            return out.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot render the report as PDF", ex);
        }
    }

    private PdfPCell pdfCell(ReportCell value, com.lowagie.text.Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(string(value), font));
        cell.setPadding(3);
        cell.setHorizontalAlignment(switch (value.kind()) {
            case MONEY, NUMBER, PERCENT -> Element.ALIGN_RIGHT;
            default -> Element.ALIGN_LEFT;
        });
        return cell;
    }

    private float[] weights(List<ReportColumn> columns) {
        float[] weights = new float[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            float weight = columns.get(i).weight();
            weights[i] = weight > 0 ? weight : 10f;
        }
        return weights;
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

    /** Giá trị dạng chuỗi cho CSV/PDF (Excel tự dùng số thật). */
    String string(ReportCell cell) {
        Object value = cell.value();
        if (value == null || (value instanceof String text && text.isBlank())) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return switch (cell.kind()) {
                case MONEY -> new DecimalFormat("#,##0").format(decimal);
                case PERCENT -> decimal.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
                default -> decimal.stripTrailingZeros().toPlainString();
            };
        }
        if (value instanceof Number number) {
            return String.valueOf(number);
        }
        return String.valueOf(value);
    }

    private String plain(ReportCell cell) {
        String text = string(cell);
        if (cell.kind() != CellKind.TEXT && cell.value() instanceof Number) {
            return text;
        }
        return sanitizeFormula(text);
    }

    private int maxColumns(ReportDocument document) {
        return document.sections().stream()
                .mapToInt(section -> section.columns().size())
                .max()
                .orElse(1);
    }

    private String sheetName(String fileBaseName) {
        String name = fileBaseName == null || fileBaseName.isBlank() ? "Report" : fileBaseName;
        return name.length() > 31 ? name.substring(0, 31) : name;
    }

    private record Styles(CellStyle title, CellStyle meta, CellStyle heading, CellStyle header,
                          CellStyle text, CellStyle money, CellStyle number, CellStyle percent,
                          CellStyle totalsText, CellStyle totalsMoney, CellStyle totalsNumber,
                          CellStyle totalsPercent) {

        CellStyle forKind(CellKind kind) {
            return switch (kind) {
                case MONEY -> money;
                case NUMBER -> number;
                case PERCENT -> percent;
                default -> text;
            };
        }

        CellStyle totals(CellKind kind) {
            return switch (kind) {
                case MONEY -> totalsMoney;
                case NUMBER -> totalsNumber;
                case PERCENT -> totalsPercent;
                default -> totalsText;
            };
        }
    }

    private Styles styles(Workbook workbook) {
        CellStyle title = bordered(workbook, true, (short) 14, null, HorizontalAlignment.LEFT, null);
        CellStyle meta = bordered(workbook, false, (short) 10, null, HorizontalAlignment.LEFT, null);
        CellStyle heading = bordered(workbook, true, (short) 11, null, HorizontalAlignment.LEFT, null);
        CellStyle header = bordered(workbook, true, (short) 10, IndexedColors.DARK_RED, HorizontalAlignment.CENTER, null);
        CellStyle text = bordered(workbook, false, (short) 10, null, HorizontalAlignment.LEFT, null);
        CellStyle money = bordered(workbook, false, (short) 10, null, HorizontalAlignment.RIGHT, "#,##0");
        CellStyle number = bordered(workbook, false, (short) 10, null, HorizontalAlignment.RIGHT, "#,##0");
        CellStyle percent = bordered(workbook, false, (short) 10, null, HorizontalAlignment.RIGHT, "0.00");
        CellStyle totalsText = bordered(workbook, true, (short) 10, null, HorizontalAlignment.LEFT, null);
        CellStyle totalsMoney = bordered(workbook, true, (short) 10, null, HorizontalAlignment.RIGHT, "#,##0");
        CellStyle totalsNumber = bordered(workbook, true, (short) 10, null, HorizontalAlignment.RIGHT, "#,##0");
        CellStyle totalsPercent = bordered(workbook, true, (short) 10, null, HorizontalAlignment.RIGHT, "0.00");
        return new Styles(title, meta, heading, header, text, money, number, percent,
                totalsText, totalsMoney, totalsNumber, totalsPercent);
    }

    private CellStyle bordered(Workbook workbook, boolean bold, short size, IndexedColors background,
                               HorizontalAlignment alignment, String numberFormat) {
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
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        if (numberFormat != null) {
            style.setDataFormat(workbook.createDataFormat().getFormat(numberFormat));
        }
        return style;
    }
}
