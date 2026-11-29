package com.familyfund.finance.internal.service;

import com.familyfund.finance.internal.dto.request.ConfirmSettlementBalanceRequest;
import com.familyfund.finance.internal.dto.request.ReconcileSettlementRequest;
import com.familyfund.finance.internal.dto.request.RejectSettlementRequest;
import com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest;
import com.familyfund.finance.internal.dto.response.SettlementResponse;

import java.io.InputStream;

/**
 * Service contract for managing expense settlements and receipts (US-54, US-12, US-55, US-56).
 */
public interface SettlementService {

    /**
     * Submits expense receipts for an advance voucher, records actual expense amount,
     * updates status to ChoDoiSoat, and notifies event treasurer (US-54).
     */
    SettlementResponse submitReceipts(SubmitReceiptsRequest request);

    /**
     * Reconciles expense receipts against an advance voucher, calculates difference
     * (actual_expense - advance), and notifies the recipient member. A zero balance closes the
     * advance voucher immediately. A nonzero balance awaits refund or reimbursement confirmation.
     */
    SettlementResponse reconcileSettlement(ReconcileSettlementRequest request);

    /**
     * Rejects submitted expense receipts, sets status to 'NeedsExplanation',
     * records rejection reason, activates block flag for event closing,
     * and notifies recipient to resubmit receipts or refund advance (US-55).
     */
    SettlementResponse rejectSettlement(RejectSettlementRequest request);

    /**
     * Confirms receipt of excess advance refund (hoàn ứng) or disbursement of deficit reimbursement (chi bù),
     * closes the settlement voucher to 'Settled' (Đã tất toán), and notifies recipient (US-56).
     */
    SettlementResponse confirmSettlementBalance(ConfirmSettlementBalanceRequest request);

    /**
     * Retrieves an expense settlement voucher by its settlement ID.
     */
    SettlementResponse getSettlementById(String settlementVoucherId);

    ReceiptDownload downloadReceipt(String settlementVoucherId, String fileName);

    record ReceiptDownload(InputStream stream, String mimeType) {}

    /**
     * Retrieves an expense settlement voucher associated with an advance voucher.
     */
    SettlementResponse getSettlementByAdvanceVoucherId(String advanceVoucherId);
}

