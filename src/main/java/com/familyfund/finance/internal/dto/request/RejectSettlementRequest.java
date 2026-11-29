package com.familyfund.finance.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for rejecting expense receipts and demanding explanation/refund (US-55).
 *
 * @param advanceVoucherId ID of the advance voucher (or settlement voucher ID) to reject.
 * @param rejectionReason  Reason why receipts were rejected (e.g., missing invoices, unreasonable overrun).
 */
public record RejectSettlementRequest(
        String advanceVoucherId,

        @NotBlank(message = "Lý do từ chối không được để trống")
        @Size(max = 1000, message = "Lý do từ chối không được vượt quá 1000 ký tự")
        String rejectionReason
) {
}
