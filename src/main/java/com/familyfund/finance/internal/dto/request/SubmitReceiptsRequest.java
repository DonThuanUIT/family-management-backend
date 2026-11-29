package com.familyfund.finance.internal.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.List;

/**
 * Request payload for submitting expense receipts for an advance voucher (US-54).
 */
public record SubmitReceiptsRequest(
        @NotBlank(message = "Mã phiếu tạm ứng (advanceVoucherId) không được để trống")
        String advanceVoucherId,

        @NotNull(message = "Số tiền chi tiêu thực tế (actualExpenseAmount) không được để trống")
        @DecimalMin(value = "0.0", inclusive = true, message = "Số tiền chi tiêu thực tế phải lớn hơn hoặc bằng 0")
        BigDecimal actualExpenseAmount,

        String expenseNotes,

        String invoiceAttachmentUrl,

        List<MultipartFile> files
) {
    public SubmitReceiptsRequest(String advanceVoucherId, BigDecimal actualExpenseAmount, String expenseNotes, String invoiceAttachmentUrl) {
        this(advanceVoucherId, actualExpenseAmount, expenseNotes, invoiceAttachmentUrl, null);
    }
}
