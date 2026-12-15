package com.familyfund.event.internal.service;

import java.time.Instant;

/**
 * Synchronizes time-based event lifecycle transitions (e.g. closing registration at deadline
 * and starting Ongoing when the scheduled event time arrives).
 */
public interface EventLifecycleSyncService {

    /**
     * Transitions all eligible events as of {@code now}.
     *
     * @param now reference timestamp
     * @return number of status transitions performed
     */
    int syncEventStatuses(Instant now);
}
