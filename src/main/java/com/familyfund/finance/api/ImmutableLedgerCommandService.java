package com.familyfund.finance.api;

import java.math.BigDecimal;

/**
 * Public contract for writing to the immutable general ledger (US-13, US-58).
 */
public interface ImmutableLedgerCommandService {

    /**
     * Records an event surplus transfer into the immutable general ledger with running balance
     * update and cryptographic SHA-256 hash chaining (US-58).
     *
     * @param eventId              ID of the event being closed
     * @param clanId               ID of the owning clan
     * @param surplusAmount        Surplus monetary amount to transfer into general fund (> 0)
     * @param description          Transaction narration / reason
     * @param approvedByAccountId  Account ID of Clan Head / Admin who approves the event closure
     * @return Generated transaction ID (TX...)
     */
    String recordSurplusTransfer(String eventId, String clanId, BigDecimal surplusAmount,
                                 String description, String approvedByAccountId);
}
