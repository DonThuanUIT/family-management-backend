package com.familyfund.finance.internal.service;

import com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest;
import com.familyfund.finance.internal.dto.response.SettlementResponse;

/**
 * Service contract for managing expense settlements and receipts (US-54).
 */
public interface SettlementService {

    /**
     * Submits expense receipts for an advance voucher, records actual expense amount,
     * updates status to ChoDoiSoat, and notifies event treasurer (US-54).
     */
    SettlementResponse submitReceipts(SubmitReceiptsRequest request);

    /**
     * Retrieves an expense settlement voucher by its settlement ID.
     */
    SettlementResponse getSettlementById(String settlementVoucherId);

    /**
     * Retrieves an expense settlement voucher associated with an advance voucher.
     */
    SettlementResponse getSettlementByAdvanceVoucherId(String advanceVoucherId);
}
