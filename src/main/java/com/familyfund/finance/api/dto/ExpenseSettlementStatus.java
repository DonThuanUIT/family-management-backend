package com.familyfund.finance.api.dto;

/**
 * Status of an expense settlement voucher (US-54).
 *
 * <ul>
 *   <li>{@link #ChoDoiSoat} - Submitted by recipient with receipts, awaiting treasurer verification.</li>
 *   <li>{@link #PendingReview} - Alias of ChoDoiSoat.</li>
 *   <li>{@link #Valid} - Receipts verified as valid.</li>
 *   <li>{@link #NeedsExplanation} - Receipts need clarification or explanation.</li>
 *   <li>{@link #Settled} - Finalized and settled.</li>
 * </ul>
 */
public enum ExpenseSettlementStatus {
    ChoDoiSoat,
    PendingReview,
    Valid,
    NeedsExplanation,
    Settled
}
