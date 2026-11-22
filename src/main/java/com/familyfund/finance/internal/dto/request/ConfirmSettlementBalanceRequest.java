package com.familyfund.finance.internal.dto.request;

import jakarta.validation.constraints.DecimalMin;

import java.math.BigDecimal;

/**
 * Request payload for confirming receipt of excess advance (hoàn ứng)
 * or disbursement of extra expense deficit (chi bù) (US-56).
 *
 * @param advanceVoucherId ID of the advance voucher or settlement voucher to finalize.
 * @param amount           Amount received as refund or disbursed as extra payment.
 *                         If null, the absolute value of differenceAmount is used.
 * @param paymentMethod    Payment method (e.g. TIEN_MAT, CHUYEN_KHOAN).
 * @param notes            Notes or confirmation details from the treasurer.
 */
public record ConfirmSettlementBalanceRequest(
        String advanceVoucherId,

        @DecimalMin(value = "0", message = "Số tiền xác nhận không thể âm")
        BigDecimal amount,

        String paymentMethod,

        String notes
) {
}
