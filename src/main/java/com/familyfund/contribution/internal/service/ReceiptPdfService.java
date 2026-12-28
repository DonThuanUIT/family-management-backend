package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.api.dto.ConversionMethod;
import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.dto.response.ElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.response.InKindElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.response.MemberAllocationResponse;
import com.lowagie.text.*;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Service generating standardized electronic receipt PDFs using OpenPDF (US-49).
 */
@Slf4j
@Service
public class ReceiptPdfService {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    private BaseFont getVietnameseBaseFont() {
        try (var font = new ClassPathResource("fonts/BeVietnamPro-Regular.ttf").getInputStream()) {
            return BaseFont.createFont("BeVietnamPro-Regular.ttf", BaseFont.IDENTITY_H,
                    BaseFont.EMBEDDED, true, font.readAllBytes(), null);
        } catch (IOException | DocumentException ex) {
            throw new IllegalStateException("Không thể tải phông chữ tiếng Việt cho phiếu thu", ex);
        }
    }

    private boolean isEnglishRequest() {
        var localeContext = LocaleContextHolder.getLocaleContext();
        if (localeContext == null || localeContext.getLocale() == null) {
            return false; // Default Vietnamese to match LocaleConfig.VIETNAMESE
        }
        return "en".equalsIgnoreCase(localeContext.getLocale().getLanguage());
    }

    private String formatPaymentMethodLabel(PaymentMethod paymentMethod, boolean english) {
        if (paymentMethod == null) {
            return english ? "Cash" : "Tiền mặt";
        }
        if (english) {
            return paymentMethod.name();
        }
        return switch (paymentMethod) {
            case Cash -> "Tiền mặt";
            case BankTransfer -> "Chuyển khoản";
        };
    }

    private String formatConversionMethodLabel(ConversionMethod conversionMethod, boolean english) {
        if (conversionMethod == null) {
            return "N/A";
        }
        if (english) {
            return conversionMethod.name();
        }
        return switch (conversionMethod) {
            case BtcBenchmark -> "Định mức BTC";
            case Invoice -> "Hóa đơn";
            case Agreement -> "Thỏa thuận";
        };
    }

    public byte[] generateCashReceiptPdf(ElectronicReceiptResponse receipt, String clanName) {
        boolean english = isEnglishRequest();
        String methodLabel = formatPaymentMethodLabel(receipt.paymentMethod(), english);
        String category = english
                ? "Cash / Bank Transfer (" + methodLabel + ")"
                : "Tiền mặt / Chuyển khoản (" + methodLabel + ")";
        return buildReceiptPdf(
                receipt.receiptNumber(),
                clanName,
                receipt.eventName(),
                receipt.payerMemberName(),
                receipt.payerMemberId(),
                receipt.receiverAccountId(),
                category,
                receipt.amount(),
                receipt.amountInWords(),
                null, // No in-kind details
                receipt.contributionDate(),
                receipt.allocations(),
                english
        );
    }

    public byte[] generateInKindReceiptPdf(InKindElectronicReceiptResponse receipt, String clanName) {
        boolean english = isEnglishRequest();
        String qty = receipt.quantity() != null ? receipt.quantity().stripTrailingZeros().toPlainString() : "1";
        String unit = receipt.unit() != null ? receipt.unit() : (english ? "item(s)" : "đơn vị");
        String conversionLabel = formatConversionMethodLabel(receipt.conversionMethod(), english);
        String inKindDesc = english
                ? String.format("%s - %s %s (Converted: %s)", receipt.itemName(), qty, unit, conversionLabel)
                : String.format("%s - %s %s (Quy đổi: %s)", receipt.itemName(), qty, unit, conversionLabel);

        return buildReceiptPdf(
                receipt.receiptNumber(),
                clanName,
                receipt.eventName(),
                receipt.payerMemberName(),
                receipt.payerMemberId(),
                receipt.receiverAccountId(),
                english ? "In-Kind Contribution" : "Đóng góp hiện vật",
                receipt.convertedMonetaryValue(),
                receipt.convertedMonetaryValueInWords(),
                inKindDesc,
                receipt.contributionDate(),
                receipt.allocations(),
                english
        );
    }

    private byte[] buildReceiptPdf(
            String receiptNumber,
            String clanName,
            String eventName,
            String payerName,
            String payerMemberId,
            String receiverAccountId,
            String contributionCategory,
            BigDecimal amount,
            String amountInWords,
            String inKindDetails,
            Instant contributionDate,
            List<MemberAllocationResponse> allocations,
            boolean english
    ) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Document document = new Document(PageSize.A5, 30, 30, 25, 25);
            PdfWriter.getInstance(document, out);
            document.open();

            DecimalFormat currencyFormatter = new DecimalFormat("#,##0");
            BaseFont baseFont = getVietnameseBaseFont();
            Font titleFont = new Font(baseFont, 14, Font.BOLD, new Color(139, 0, 0));
            Font subTitleFont = new Font(baseFont, 9, Font.NORMAL, Color.DARK_GRAY);
            Font sectionFont = new Font(baseFont, 10, Font.BOLD, Color.BLACK);
            Font regularFont = new Font(baseFont, 9, Font.NORMAL, Color.BLACK);
            Font boldFont = new Font(baseFont, 9, Font.BOLD, Color.BLACK);
            Font italicFont = new Font(baseFont, 8, Font.ITALIC, Color.GRAY);

            // Clan Header
            String displayClan = (clanName != null && !clanName.isBlank())
                    ? clanName.toUpperCase()
                    : (english ? "FAMILY CLAN MANAGEMENT" : "QUẢN LÝ DÒNG HỌ");
            Paragraph clanHeader = new Paragraph(displayClan, titleFont);
            clanHeader.setAlignment(Element.ALIGN_CENTER);
            document.add(clanHeader);

            Paragraph nationalMotto = new Paragraph(
                    english
                            ? "FAMILY CLAN & COMMUNITY FUND\nTransparency - Integrity - Solidarity"
                            : "QUỸ DÒNG HỌ & CỘNG ĐỒNG\nMinh bạch - Chính trực - Đoàn kết",
                    subTitleFont
            );
            nationalMotto.setAlignment(Element.ALIGN_CENTER);
            document.add(nationalMotto);

            document.add(new Paragraph("----------------------------------------", subTitleFont));

            // Receipt Title
            Paragraph receiptTitle = new Paragraph(
                    english ? "ELECTRONIC RECEIPT" : "PHIẾU THU ĐIỆN TỬ",
                    titleFont
            );
            receiptTitle.setAlignment(Element.ALIGN_CENTER);
            receiptTitle.setSpacingBefore(5);
            receiptTitle.setSpacingAfter(3);
            document.add(receiptTitle);

            Paragraph codePara = new Paragraph(
                    (english ? "Receipt No: " : "Số phiếu: ") + receiptNumber,
                    boldFont
            );
            codePara.setAlignment(Element.ALIGN_CENTER);
            codePara.setSpacingAfter(10);
            document.add(codePara);

            // Details Table
            PdfPTable table = new PdfPTable(2);
            table.setWidthPercentage(100);
            table.setWidths(new float[]{35f, 65f});

            addTableRow(
                    table,
                    english ? "Event:" : "Sự kiện:",
                    eventName != null ? eventName : (english ? "General Event" : "Sự kiện chung"),
                    boldFont,
                    regularFont
            );
            addTableRow(
                    table,
                    english ? "Contributor / Payer:" : "Người đóng góp:",
                    (payerName != null ? payerName : "N/A")
                            + (english ? " (ID: " : " (Mã: ")
                            + payerMemberId
                            + ")",
                    boldFont,
                    regularFont
            );
            addTableRow(
                    table,
                    english ? "Contribution Form:" : "Hình thức đóng góp:",
                    contributionCategory,
                    boldFont,
                    regularFont
            );

            if (inKindDetails != null) {
                addTableRow(
                        table,
                        english ? "In-Kind Details:" : "Chi tiết hiện vật:",
                        inKindDetails,
                        boldFont,
                        regularFont
                );
            }

            String formattedAmount = (amount != null ? currencyFormatter.format(amount) : "0") + " VND";
            addTableRow(
                    table,
                    english ? "Contribution Value:" : "Giá trị đóng góp:",
                    formattedAmount,
                    boldFont,
                    boldFont
            );
            addTableRow(
                    table,
                    english ? "In Words:" : "Bằng chữ:",
                    amountInWords != null ? amountInWords : "N/A",
                    boldFont,
                    regularFont
            );

            String formattedDate = contributionDate != null ? DATE_FORMATTER.format(contributionDate) : "N/A";
            addTableRow(
                    table,
                    english ? "Recorded Date:" : "Ngày ghi nhận:",
                    formattedDate,
                    boldFont,
                    regularFont
            );
            addTableRow(
                    table,
                    english ? "Received by (Treasurer):" : "Người thu (Thủ quỹ):",
                    receiverAccountId != null ? receiverAccountId : (english ? "System" : "Hệ thống"),
                    boldFont,
                    regularFont
            );

            document.add(table);

            // Allocations (if any)
            if (allocations != null && !allocations.isEmpty()) {
                Paragraph allocTitle = new Paragraph(
                        english ? "\nFamily Member Allocations:" : "\nPhân bổ cho thành viên gia đình:",
                        sectionFont
                );
                allocTitle.setSpacingAfter(5);
                document.add(allocTitle);

                PdfPTable allocTable = new PdfPTable(3);
                allocTable.setWidthPercentage(100);
                allocTable.setWidths(new float[]{30f, 40f, 30f});

                addCellHeader(allocTable, english ? "Member ID" : "Mã thành viên", boldFont);
                addCellHeader(allocTable, english ? "Full Name" : "Họ và tên", boldFont);
                addCellHeader(allocTable, english ? "Allocated Amount" : "Số tiền phân bổ", boldFont);

                for (MemberAllocationResponse alloc : allocations) {
                    addCell(allocTable, alloc.memberId(), regularFont);
                    addCell(allocTable, alloc.memberName() != null ? alloc.memberName() : "N/A", regularFont);
                    addCell(allocTable, (alloc.recordedAmount() != null ? currencyFormatter.format(alloc.recordedAmount()) : "0") + " VND", regularFont);
                }
                document.add(allocTable);
            }

            // Signature block
            Paragraph signPara = new Paragraph(
                    (english ? "\nIssued Date: " : "\nNgày xuất phiếu: ") + DATE_FORMATTER.format(Instant.now()),
                    italicFont
            );
            signPara.setAlignment(Element.ALIGN_RIGHT);
            document.add(signPara);

            Paragraph footerThanks = new Paragraph(
                    english
                            ? "\nThe Clan Management Board sincerely appreciates your generous contribution!"
                            : "\nBan Quản lý Dòng họ xin trân trọng cảm ơn tấm lòng đóng góp của Quý vị!",
                    italicFont
            );
            footerThanks.setAlignment(Element.ALIGN_CENTER);
            document.add(footerThanks);

            document.close();
            return out.toByteArray();
        } catch (Exception e) {
            log.error("Failed to generate receipt PDF for receipt number {}: {}", receiptNumber, e.getMessage(), e);
            throw new RuntimeException("Error rendering electronic receipt PDF", e);
        }
    }

    private void addTableRow(PdfPTable table, String label, String value, Font labelFont, Font valueFont) {
        PdfPCell cell1 = new PdfPCell(new Phrase(label, labelFont));
        cell1.setBorder(Rectangle.NO_BORDER);
        cell1.setPadding(3);
        table.addCell(cell1);

        PdfPCell cell2 = new PdfPCell(new Phrase(value, valueFont));
        cell2.setBorder(Rectangle.NO_BORDER);
        cell2.setPadding(3);
        table.addCell(cell2);
    }

    private void addCellHeader(PdfPTable table, String text, Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setBackgroundColor(new Color(240, 240, 240));
        cell.setPadding(4);
        table.addCell(cell);
    }

    private void addCell(PdfPTable table, String text, Font font) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setPadding(4);
        table.addCell(cell);
    }
}
