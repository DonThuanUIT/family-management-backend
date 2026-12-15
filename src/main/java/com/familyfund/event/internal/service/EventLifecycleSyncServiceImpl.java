package com.familyfund.event.internal.service;

import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.function.Supplier;

/**
 * Synchronizes overdue event registration deadlines and scheduled event start transitions across clans.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventLifecycleSyncServiceImpl implements EventLifecycleSyncService {

    private final EventRepository eventRepository;
    private final EventLifecycleTransitionProcessor transitionProcessor;

    @Override
    public int syncEventStatuses(Instant now) {
        Instant checkTime = now != null ? now : Instant.now();
        int transitioned = 0;

        for (Event event : eventRepository.findRegistrationOpenPastCutoff(checkTime)) {
            transitioned += runForTenant(event, () ->
                    transitionProcessor.transitionStatus(
                            event.getEventId(), EventStatus.RegistrationOpen, EventStatus.RegistrationClosed));
        }

        for (Event event : eventRepository.findRegistrationClosedReachedStart(checkTime)) {
            transitioned += runForTenant(event, () ->
                    transitionProcessor.transitionStatus(
                            event.getEventId(), EventStatus.RegistrationClosed, EventStatus.Ongoing));
        }

        return transitioned;
    }

    private int runForTenant(Event event, Supplier<Boolean> action) {
        try {
            TenantContext.setClanId(event.getClanId());
            return Boolean.TRUE.equals(action.get()) ? 1 : 0;
        } catch (RuntimeException ex) {
            log.warn("Failed automatic lifecycle transition for event {} (clan {}): {}",
                    event.getEventId(), event.getClanId(), ex.getMessage());
            return 0;
        } finally {
            TenantContext.clear();
        }
    }
}
