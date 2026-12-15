package com.familyfund.event.internal.service;

import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Executes a single automatic event lifecycle status transition inside its own transaction.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventLifecycleTransitionProcessor {

    private final EventRepository eventRepository;

    /**
     * Transitions the event from {@code expectedStatus} to {@code targetStatus} if still eligible.
     */
    @Transactional
    public boolean transitionStatus(String eventId, EventStatus expectedStatus, EventStatus targetStatus) {
        Optional<Event> opt = eventRepository.findById(eventId);
        if (opt.isEmpty()) {
            return false;
        }
        Event event = opt.get();
        if (event.getStatus() != expectedStatus || !event.getStatus().canTransitionTo(targetStatus)) {
            return false;
        }
        event.setStatus(targetStatus);
        eventRepository.save(event);
        log.info("Auto-transitioned event {} (clan {}) status: {} -> {}",
                event.getEventId(), event.getClanId(), expectedStatus, targetStatus);
        return true;
    }
}
