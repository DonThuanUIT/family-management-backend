package com.familyfund.event.internal.service;

import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class EventLifecycleSyncServiceImplTest {

    @Mock
    private EventRepository eventRepository;

    @AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("#272: Auto-closes past registration deadlines and starts events whose eventDatetime arrived")
    void syncEventStatuses_transitionsExpiredRegistrationAndStartedEvents() {
        Instant now = Instant.now();
        Event pastDeadlineEvent = Event.builder()
                .eventId("EVT_1")
                .clanId("CLAN_A")
                .eventName("Giỗ Tổ")
                .eventDatetime(now.plus(3, ChronoUnit.DAYS))
                .registrationDeadline(now.minus(1, ChronoUnit.HOURS))
                .status(EventStatus.RegistrationOpen)
                .build();

        Event startedEvent = Event.builder()
                .eventId("EVT_2")
                .clanId("CLAN_B")
                .eventName("Họp Họ")
                .eventDatetime(now.minus(10, ChronoUnit.MINUTES))
                .status(EventStatus.RegistrationClosed)
                .build();

        when(eventRepository.findRegistrationOpenPastCutoff(now)).thenReturn(List.of(pastDeadlineEvent));
        when(eventRepository.findRegistrationClosedReachedStart(now)).thenReturn(List.of(startedEvent));
        when(eventRepository.findById("EVT_1")).thenReturn(Optional.of(pastDeadlineEvent));
        when(eventRepository.findById("EVT_2")).thenReturn(Optional.of(startedEvent));
        when(eventRepository.save(any(Event.class))).thenAnswer(inv -> inv.getArgument(0));

        EventLifecycleTransitionProcessor processor = new EventLifecycleTransitionProcessor(eventRepository);
        EventLifecycleSyncServiceImpl syncService = new EventLifecycleSyncServiceImpl(eventRepository, processor);

        int transitions = syncService.syncEventStatuses(now);

        assertEquals(2, transitions);
        assertEquals(EventStatus.RegistrationClosed, pastDeadlineEvent.getStatus());
        assertEquals(EventStatus.Ongoing, startedEvent.getStatus());
        assertEquals(TenantContext.DEFAULT_CLAN_ID, TenantContext.getClanId());
        verify(eventRepository).save(pastDeadlineEvent);
        verify(eventRepository).save(startedEvent);
    }
}
