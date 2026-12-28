package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.api.dto.ConversionMethod;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.dto.response.ElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.response.InKindElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.response.MemberAllocationResponse;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class ReceiptPdfServiceTest {

    private final ReceiptPdfService receiptPdfService = new ReceiptPdfService();

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
    }

    private ElectronicReceiptResponse sampleCashReceipt() {
        return new ElectronicReceiptResponse(
                "PT-2026-0001",
                "CC_001",
                "EVT_001",
                "Giỗ Tổ 2026",
                "MEM_001",
                "Nguyễn Văn A",
                "ACC_TREASURER",
                new BigDecimal("1500000"),
                "Một triệu năm trăm nghìn đồng",
                PaymentMethod.BankTransfer,
                Instant.parse("2026-03-23T08:30:00Z"),
                List.of(new MemberAllocationResponse("MEM_001", "Nguyễn Văn A", new BigDecimal("1500000")))
        );
    }

    private InKindElectronicReceiptResponse sampleInKindReceipt() {
        return new InKindElectronicReceiptResponse(
                "PTHV-2026-0002",
                "IK_001",
                "EVT_001",
                "Giỗ Tổ 2026",
                "MEM_002",
                "Nguyễn Thị B",
                "ACC_TREASURER",
                "Gạo nếp",
                new BigDecimal("20"),
                "kg",
                ConversionMethod.BtcBenchmark,
                new BigDecimal("600000"),
                "Sáu trăm nghìn đồng",
                InKindProcessingStatus.Consumed,
                Instant.parse("2026-03-23T09:00:00Z"),
                List.of(new MemberAllocationResponse("MEM_002", "Nguyễn Thị B", new BigDecimal("600000")))
        );
    }

    private String extractText(byte[] pdfBytes) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    @Test
    @DisplayName("Cash and in-kind receipts render Vietnamese labels by default and for vi-VN locale")
    void generateReceipts_VietnameseLocale() throws Exception {
        LocaleContextHolder.setLocale(Locale.forLanguageTag("vi-VN"));

        String cashText = extractText(receiptPdfService.generateCashReceiptPdf(sampleCashReceipt(), "Dòng Họ Nguyễn"));
        assertThat(cashText)
                .contains("PHIẾU THU ĐIỆN TỬ")
                .contains("Số phiếu: PT-2026-0001")
                .contains("Người đóng góp:")
                .contains("Tiền mặt / Chuyển khoản (Chuyển khoản)")
                .contains("Giá trị đóng góp:")
                .contains("Phân bổ cho thành viên gia đình:")
                .contains("Mã thành viên")
                .contains("Họ và tên")
                .contains("Số tiền phân bổ")
                .contains("Ngày xuất phiếu:")
                .doesNotContain("ELECTRONIC RECEIPT");

        String inKindText = extractText(receiptPdfService.generateInKindReceiptPdf(sampleInKindReceipt(), "Dòng Họ Nguyễn"));
        assertThat(inKindText)
                .contains("PHIẾU THU ĐIỆN TỬ")
                .contains("Đóng góp hiện vật")
                .contains("Chi tiết hiện vật:")
                .contains("Quy đổi: Định mức BTC")
                .doesNotContain("ELECTRONIC RECEIPT");
    }

    @Test
    @DisplayName("Cash and in-kind receipts render English labels for en-US locale")
    void generateReceipts_EnglishLocale() throws Exception {
        LocaleContextHolder.setLocale(Locale.US);

        String cashText = extractText(receiptPdfService.generateCashReceiptPdf(sampleCashReceipt(), "Nguyen Clan"));
        assertThat(cashText)
                .contains("ELECTRONIC RECEIPT")
                .contains("Receipt No: PT-2026-0001")
                .contains("Contributor / Payer:")
                .contains("Cash / Bank Transfer (BankTransfer)")
                .contains("Contribution Value:")
                .contains("Family Member Allocations:")
                .contains("Member ID")
                .contains("Full Name")
                .contains("Allocated Amount")
                .contains("Issued Date:")
                .doesNotContain("PHIẾU THU ĐIỆN TỬ");

        String inKindText = extractText(receiptPdfService.generateInKindReceiptPdf(sampleInKindReceipt(), "Nguyen Clan"));
        assertThat(inKindText)
                .contains("ELECTRONIC RECEIPT")
                .contains("In-Kind Contribution")
                .contains("In-Kind Details:")
                .contains("Converted: BtcBenchmark");
    }
}
