package com.familyfund.finance.internal.dto.request;

import jakarta.validation.constraints.DecimalMin;

import java.math.BigDecimal;

/**
 * Request payload for reconciling expense receipts and settling an advance voucher (US-12).
 *
 * @param advanceVoucherId     ID of the advance voucher to reconcile (e.g. ADV_...)
 * @param actualExpenseAmount  Actual expense amount approved/verified by treasurer. If omitted,
 *                             the previously submitted amount or advance amount is used.
 * @param expenseNotes         Notes or comments from the treasurer during reconciliation.
 */
public record ReconcileSettlementRequest(
        String advanceVoucherId,

        @DecimalMin(value = "0", message = "Số tiền thực chi không thể âm")
        BigDecimal actualExpenseAmount,

        String expenseNotes
) {
}
