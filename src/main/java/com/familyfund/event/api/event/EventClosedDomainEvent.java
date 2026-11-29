package com.familyfund.event.api.event;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Domain event published when an event lifecycle transitions to Closed (US-13, US-58).
 */
public record EventClosedDomainEvent(
        String eventId,
        String clanId,
        String eventName,
        BigDecimal estimatedBudget,
        BigDecimal actualExpense,
        BigDecimal surplusAmount,
        String closedByAccountId,
        Instant closedAt
) {
}
