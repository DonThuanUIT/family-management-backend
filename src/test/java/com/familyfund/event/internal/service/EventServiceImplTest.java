package com.familyfund.event.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.event.EventClosedDomainEvent;
import com.familyfund.event.api.event.EventOpenedDomainEvent;
import com.familyfund.event.api.event.EventScheduleChangedDomainEvent;
import com.familyfund.event.internal.dto.request.AssignPersonnelRequest;
import com.familyfund.event.internal.dto.request.CreateEventRequest;
import com.familyfund.event.internal.dto.request.UpdateEventRequest;
import com.familyfund.event.internal.dto.request.UpdateEventStatusRequest;
import com.familyfund.event.internal.dto.response.EventDetailResponse;
import com.familyfund.event.internal.dto.response.EventNotificationResponse;
import com.familyfund.event.internal.dto.response.EventPersonnelResponse;
import com.familyfund.event.internal.dto.response.EventResponse;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.entity.EventNotification;
import com.familyfund.event.internal.entity.EventPersonnel;
import com.familyfund.event.internal.mapper.EventMapper;
import com.familyfund.event.internal.repository.EventNotificationRepository;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.util.EventIdGenerator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@Tag("unit")
class EventServiceImplTest {

    private static final String CLAN_ID = "CLAN_NGUYEN";
    private static final String ACCOUNT_ID = "ACC_CREATOR";
    private static final String EVENT_ID = "EVT_2026_TEST";

    @Mock
    private EventRepository eventRepository;

    @Mock
    private EventPersonnelRepository eventPersonnelRepository;

    @Mock
    private EventNotificationRepository eventNotificationRepository;

    @Spy
    private EventMapper eventMapper = Mappers.getMapper(EventMapper.class);

    @Mock
    private EventIdGenerator eventIdGenerator;

    @Mock
    private CurrentUserProvider currentUserProvider;

    @Mock
    private GenealogyQueryService genealogyQueryService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private com.familyfund.event.internal.repository.EventTaskRepository eventTaskRepository;

    @Mock
    private com.familyfund.core.tenant.AuthenticatedTenantGuard tenantGuard;

    @InjectMocks
    private EventServiceImpl eventService;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(ACCOUNT_ID));
        when(eventIdGenerator.generate()).thenReturn(EVENT_ID);
        when(eventRepository.saveAndFlush(any(Event.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("Create event")
    class CreateEvent {

        @Test
        @DisplayName("Successfully creates event with status Draft and generated ID")
        void success() {
            Instant futureTime = Instant.now().plusSeconds(30L * 24 * 3600);
            CreateEventRequest request = new CreateEventRequest(
                    "Giỗ Tổ 2026",
                    futureTime,
                    "10/03 Bính Ngọ",
                    "Từ đường Họ Nguyễn",
                    BigDecimal.valueOf(50_000_000),
                    "Lễ giỗ tổ truyền thống"
            );

            EventResponse response = eventService.createEvent(request);

            assertNotNull(response);
            assertEquals(EVENT_ID, response.eventId());
            assertEquals(CLAN_ID, response.clanId());
            assertEquals("Giỗ Tổ 2026", response.eventName());
            assertEquals(EventStatus.Draft, response.status());
            assertEquals(ACCOUNT_ID, response.createdBy());
            assertEquals(BigDecimal.valueOf(50_000_000), response.estimatedBudget());

            ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
            verify(eventRepository).saveAndFlush(captor.capture());
            Event saved = captor.getValue();
            assertEquals(EVENT_ID, saved.getEventId());
            assertEquals(CLAN_ID, saved.getClanId());
            assertEquals(EventStatus.Draft, saved.getStatus());
        }

        @Test
        @DisplayName("Fails when estimated budget is negative")
        void negativeBudget() {
            CreateEventRequest request = new CreateEventRequest(
                    "Giỗ Tổ 2026",
                    Instant.now().plusSeconds(30L * 24 * 3600),
                    null,
                    "Từ đường Họ Nguyễn",
                    BigDecimal.valueOf(-100),
                    null
            );

            assertThrows(BadRequestException.class, () -> eventService.createEvent(request));
        }

        @Test
        @DisplayName("#272: Rejects creating event in the past")
        void pastDatetimeRejected() {
            CreateEventRequest request = new CreateEventRequest(
                    "Giỗ Tổ quá khứ",
                    Instant.now().minusSeconds(3600),
                    null,
                    "Từ đường Họ Nguyễn",
                    BigDecimal.ZERO,
                    null
            );

            assertThrows(BadRequestException.class, () -> eventService.createEvent(request));
        }

        @Test
        @DisplayName("#272: Rejects registrationDeadline not strictly before eventDatetime")
        void deadlineAfterEventRejected() {
            Instant eventTime = Instant.now().plusSeconds(30L * 24 * 3600);
            CreateEventRequest request = new CreateEventRequest(
                    "Giỗ Tổ",
                    eventTime,
                    null,
                    "Từ đường Họ Nguyễn",
                    BigDecimal.ZERO,
                    null,
                    eventTime.plusSeconds(3600),
                    null
            );

            assertThrows(BadRequestException.class, () -> eventService.createEvent(request));
        }

        @Test
        @DisplayName("Fails when caller account is missing")
        void unauthenticatedCaller() {
            when(currentUserProvider.currentAccountId()).thenReturn(Optional.empty());

            CreateEventRequest request = new CreateEventRequest(
                    "Giỗ Tổ 2026",
                    Instant.now().plusSeconds(30L * 24 * 3600),
                    null,
                    "Từ đường Họ Nguyễn",
                    BigDecimal.ZERO,
                    null
            );

            assertThrows(BadRequestException.class, () -> eventService.createEvent(request));
        }
    }

    @Nested
    @DisplayName("Update event details & schedule changes")
    class UpdateEvent {

        @Test
        @DisplayName("Successfully updates event and publishes EventScheduleChangedDomainEvent with VN timezone formatting")
        void updateWithScheduleChanges() {
            Instant oldTime = Instant.now().plusSeconds(30L * 24 * 3600);
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ 2026")
                    .eventDatetime(oldTime)
                    .eventDateLunar("10/03 Bính Ngọ")
                    .location("Nhà thờ tổ Chi 1")
                    .estimatedBudget(BigDecimal.valueOf(50_000_000))
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findForRegistrationUpdate(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            Instant newTime = Instant.parse("2099-04-27T08:00:00Z");
            UpdateEventRequest request = new UpdateEventRequest(
                    "Giỗ Tổ 2026 (Điều chỉnh)",
                    newTime,
                    "11/03 Bính Ngọ",
                    "Từ đường Đại Tộc",
                    BigDecimal.valueOf(55_000_000),
                    "Đổi sang từ đường lớn"
            );

            EventResponse response = eventService.updateEvent(EVENT_ID, request);

            assertNotNull(response);
            assertEquals("Giỗ Tổ 2026 (Điều chỉnh)", event.getEventName());
            assertEquals(newTime, event.getEventDatetime());
            assertEquals("11/03 Bính Ngọ", event.getEventDateLunar());
            assertEquals("Từ đường Đại Tộc", event.getLocation());

            ArgumentCaptor<EventScheduleChangedDomainEvent> eventCaptor =
                    ArgumentCaptor.forClass(EventScheduleChangedDomainEvent.class);
            verify(eventPublisher).publishEvent(eventCaptor.capture());
            EventScheduleChangedDomainEvent published = eventCaptor.getValue();

            assertEquals(EVENT_ID, published.eventId());
            assertEquals(CLAN_ID, published.clanId());
            assertTrue(published.contentChanges().contains("Thời gian dương lịch"));
            assertTrue(published.contentChanges().contains("27/04/2099 15:00"));
            assertTrue(published.contentChanges().contains("Ngày âm lịch"));
            assertTrue(published.contentChanges().contains("Địa điểm"));
        }

        @Test
        @DisplayName("#272: Rejects updating eventDatetime to a past timestamp")
        void updateWithPastDatetimeRejected() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ 2026")
                    .eventDatetime(Instant.now().plusSeconds(30L * 24 * 3600))
                    .location("Nhà thờ tổ Chi 1")
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findForRegistrationUpdate(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            UpdateEventRequest request = new UpdateEventRequest(
                    "Giỗ Tổ 2026",
                    Instant.now().minusSeconds(3600),
                    null,
                    "Nhà thờ tổ Chi 1",
                    BigDecimal.ZERO,
                    null
            );

            assertThrows(BadRequestException.class, () -> eventService.updateEvent(EVENT_ID, request));
        }

        @Test
        @DisplayName("Does not publish schedule change event when only description or name changes")
        void updateWithoutScheduleChanges() {
            Instant time = Instant.now().plusSeconds(30L * 24 * 3600);
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ 2026")
                    .eventDatetime(time)
                    .eventDateLunar("10/03 Bính Ngọ")
                    .location("Nhà thờ tổ Chi 1")
                    .estimatedBudget(BigDecimal.valueOf(50_000_000))
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findForRegistrationUpdate(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            UpdateEventRequest request = new UpdateEventRequest(
                    "Giỗ Tổ 2026",
                    time,
                    "10/03 Bính Ngọ",
                    "Nhà thờ tổ Chi 1",
                    BigDecimal.valueOf(50_000_000),
                    "Cập nhật thêm lưu ý trang phục"
            );

            eventService.updateEvent(EVENT_ID, request);

            verify(eventPublisher, never()).publishEvent(any(EventScheduleChangedDomainEvent.class));
        }

        @Test
        @DisplayName("Fails to update when event is Closed")
        void updateClosedEventFails() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .status(EventStatus.Closed)
                    .build();
            when(eventRepository.findForRegistrationUpdate(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            UpdateEventRequest request = new UpdateEventRequest(
                    "Tên mới", Instant.now(), null, "Địa điểm", BigDecimal.ZERO, null
            );

            assertThrows(BusinessRuleException.class, () -> eventService.updateEvent(EVENT_ID, request));
        }
    }

    @Nested
    @DisplayName("Lifecycle status transitions")
    class LifecycleTransitions {

        @Test
        @DisplayName("Valid step-by-step transition from Draft to Closed, publishes EventOpenedDomainEvent on RegistrationOpen")
        void validTransitionChain() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ")
                    .eventDatetime(Instant.parse("2026-04-26T08:00:00Z"))
                    .location("Từ đường")
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            // Draft -> RegistrationOpen (should publish EventOpenedDomainEvent)
            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.RegistrationOpen));
            assertEquals(EventStatus.RegistrationOpen, event.getStatus());
            verify(eventPublisher).publishEvent(any(EventOpenedDomainEvent.class));

            // RegistrationOpen -> RegistrationClosed
            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.RegistrationClosed));
            assertEquals(EventStatus.RegistrationClosed, event.getStatus());

            // RegistrationClosed -> Ongoing
            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Ongoing));
            assertEquals(EventStatus.Ongoing, event.getStatus());

            // Ongoing -> Ended
            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Ended));
            assertEquals(EventStatus.Ended, event.getStatus());
            assertTrue(eventService.getLockPrecheck(EVENT_ID).canClose());

            // Ended -> Closed
            EventPersonnel personnel = EventPersonnel.builder()
                    .eventId(EVENT_ID)
                    .memberId("MEM_01")
                    .eventRole(EventRole.HeadOfOrganizer)
                    .isReadOnly(false)
                    .build();
            when(eventPersonnelRepository.findAllByEventId(EVENT_ID)).thenReturn(List.of(personnel));
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.CLAN_HEAD)).thenReturn(true);

            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Closed));
            assertEquals(EventStatus.Closed, event.getStatus());
            assertNotNull(event.getClosedAt());
            assertTrue(personnel.getIsReadOnly());
            verify(eventPersonnelRepository).saveAll(any());
        }

        @Test
        void precheckAndCloseBothBlockOngoingEventWithNoOutstandingItems() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .status(EventStatus.Ongoing)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.CLAN_HEAD)).thenReturn(true);

            var precheck = eventService.getLockPrecheck(EVENT_ID);
            assertFalse(precheck.canClose());
            assertEquals(0, precheck.needsExplanationCount());
            assertEquals(0, precheck.unsettledAdvanceCount());
            assertEquals(0, precheck.uncompletedTaskCount());

            var error = assertThrows(BusinessRuleException.class, () ->
                    eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Closed)));
            assertTrue(precheck.summaryMessage().contains(error.getMessage()));
            assertEquals(EventStatus.Ongoing, event.getStatus());
        }

        @Test
        @DisplayName("S4-03: Rejects HeadOfOrganizer-only attempt to transition event to Closed via PATCH /status")
        void closeByHeadOfOrganizerOnlyThrowsAccessDenied() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .status(EventStatus.Ended)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.ADMIN)).thenReturn(false);
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.CLAN_HEAD)).thenReturn(false);
            when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_HEAD_BTC"));
            when(eventPersonnelRepository.findAllByEventIdAndMemberId(EVENT_ID, "MEM_HEAD_BTC"))
                    .thenReturn(List.of(EventPersonnel.builder()
                            .eventId(EVENT_ID)
                            .memberId("MEM_HEAD_BTC")
                            .eventRole(EventRole.HeadOfOrganizer)
                            .isReadOnly(false)
                            .build()));

            assertThrows(org.springframework.security.access.AccessDeniedException.class, () ->
                    eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Closed)));
            assertEquals(EventStatus.Ended, event.getStatus());
        }

        @Test
        @DisplayName("S4-03: Allows active EventTreasurer to close an Ended event")
        void closeByActiveEventTreasurerSucceeds() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ")
                    .status(EventStatus.Ended)
                    .build();
            EventPersonnel treasurer = EventPersonnel.builder()
                    .eventId(EVENT_ID)
                    .memberId("MEM_TREASURER")
                    .eventRole(EventRole.EventTreasurer)
                    .isReadOnly(false)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.ADMIN)).thenReturn(false);
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.CLAN_HEAD)).thenReturn(false);
            when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_TREASURER"));
            when(eventPersonnelRepository.findAllByEventIdAndMemberId(EVENT_ID, "MEM_TREASURER"))
                    .thenReturn(List.of(treasurer));
            when(eventPersonnelRepository.findAllByEventId(EVENT_ID)).thenReturn(List.of(treasurer));

            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Closed));

            assertEquals(EventStatus.Closed, event.getStatus());
            assertTrue(treasurer.getIsReadOnly());
        }

        @Test
        @DisplayName("Illegal transition throws BusinessRuleException")
        void invalidTransition() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            assertThrows(BusinessRuleException.class, () ->
                    eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Ongoing)));
        }

        @Test
        @DisplayName("Updating non-existent event throws ResourceNotFoundException")
        void eventNotFound() {
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.empty());

            assertThrows(ResourceNotFoundException.class, () ->
                    eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.RegistrationOpen)));
        }

        @Test
        @DisplayName("#267: Closing event computes surplus from actual cash collected, never phantom estimatedBudget")
        void closeEvent_zeroCashHighBudget_doesNotMintPhantomSurplus() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ")
                    .estimatedBudget(new BigDecimal("50000000.00"))
                    .eventDatetime(Instant.parse("2026-04-26T08:00:00Z"))
                    .location("Từ đường")
                    .status(EventStatus.Ended)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));
            when(eventPersonnelRepository.findAllByEventId(EVENT_ID)).thenReturn(List.of());
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.CLAN_HEAD)).thenReturn(true);

            EventRepository.EventContributionSummaryProjection zeroCashSummary =
                    mock(EventRepository.EventContributionSummaryProjection.class);
            when(zeroCashSummary.getTotalCashAmount()).thenReturn(BigDecimal.ZERO);
            when(eventRepository.aggregateContributionsByEventId(EVENT_ID)).thenReturn(zeroCashSummary);

            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Closed));

            ArgumentCaptor<EventClosedDomainEvent> closedCaptor =
                    ArgumentCaptor.forClass(EventClosedDomainEvent.class);
            verify(eventPublisher).publishEvent(closedCaptor.capture());
            assertEquals(0, BigDecimal.ZERO.compareTo(closedCaptor.getValue().surplusAmount()));
            assertEquals(0, BigDecimal.ZERO.compareTo(closedCaptor.getValue().estimatedBudget()));
        }

        @Test
        @DisplayName("#267: Closing event with cashCollected=30M and verifiedExpense=12M publishes surplus=18M")
        void closeEvent_realCashSurplus_transfersExactDifference() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Giỗ Tổ")
                    .estimatedBudget(new BigDecimal("10000000.00"))
                    .eventDatetime(Instant.parse("2026-04-26T08:00:00Z"))
                    .location("Từ đường")
                    .status(EventStatus.Ended)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));
            when(eventPersonnelRepository.findAllByEventId(EVENT_ID)).thenReturn(List.of());
            when(currentUserProvider.hasAuthority(com.familyfund.core.security.SystemRoles.CLAN_HEAD)).thenReturn(true);

            EventRepository.EventContributionSummaryProjection cashSummary =
                    mock(EventRepository.EventContributionSummaryProjection.class);
            when(cashSummary.getTotalCashAmount()).thenReturn(new BigDecimal("30000000.00"));
            when(eventRepository.aggregateContributionsByEventId(EVENT_ID)).thenReturn(cashSummary);

            com.familyfund.event.internal.repository.EventTaskRepository.TaskBudgetAggregateProjection taskBudget =
                    mock(com.familyfund.event.internal.repository.EventTaskRepository.TaskBudgetAggregateProjection.class);
            when(taskBudget.getTaskId()).thenReturn("TSK_1");
            when(taskBudget.getTaskName()).thenReturn("Cỗ bàn");
            when(taskBudget.getTaskStatus()).thenReturn("Completed");
            when(taskBudget.getAdvanceBudget()).thenReturn(new BigDecimal("12000000.00"));
            when(taskBudget.getTotalAdvanceAmount()).thenReturn(new BigDecimal("12000000.00"));
            when(taskBudget.getTotalActualExpenseAmount()).thenReturn(new BigDecimal("12000000.00"));
            when(taskBudget.getVerifiedActualExpenseAmount()).thenReturn(new BigDecimal("12000000.00"));
            when(taskBudget.getAdvanceVoucherCount()).thenReturn(1);
            when(taskBudget.getSettlementVoucherCount()).thenReturn(1);
            when(taskBudget.getNeedsExplanationCount()).thenReturn(0);
            when(eventTaskRepository.aggregateTaskBudgetsByEventId(EVENT_ID)).thenReturn(List.of(taskBudget));

            eventService.updateEventStatus(EVENT_ID, new UpdateEventStatusRequest(EventStatus.Closed));

            ArgumentCaptor<EventClosedDomainEvent> closedCaptor =
                    ArgumentCaptor.forClass(EventClosedDomainEvent.class);
            verify(eventPublisher).publishEvent(closedCaptor.capture());
            assertEquals(0, new BigDecimal("18000000.00").compareTo(closedCaptor.getValue().surplusAmount()));
            assertEquals(0, new BigDecimal("30000000.00").compareTo(closedCaptor.getValue().estimatedBudget()));
            assertEquals(0, new BigDecimal("12000000.00").compareTo(closedCaptor.getValue().actualExpense()));
        }
    }

    @Nested
    @DisplayName("Assign event personnel")
    class AssignPersonnel {

        @Test
        @DisplayName("Successfully assigns HeadOfOrganizer, EventTreasurer, and OrganizerMember")
        void success() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            when(genealogyQueryService.findMemberSummary("MEM_HEAD"))
                    .thenReturn(Optional.of(new MemberSummaryDto("MEM_HEAD", "Nguyễn Văn Trưởng", CLAN_ID, "BR_1")));
            when(genealogyQueryService.findMemberSummary("MEM_TREASURER"))
                    .thenReturn(Optional.of(new MemberSummaryDto("MEM_TREASURER", "Nguyễn Thị Quỹ", CLAN_ID, "BR_1")));
            when(genealogyQueryService.findMemberSummary("MEM_MEMBER"))
                    .thenReturn(Optional.of(new MemberSummaryDto("MEM_MEMBER", "Nguyễn Văn Viên", CLAN_ID, "BR_1")));

            when(eventPersonnelRepository.saveAllAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

            AssignPersonnelRequest request = new AssignPersonnelRequest(List.of(
                    new AssignPersonnelRequest.PersonnelItem("MEM_HEAD", EventRole.HeadOfOrganizer),
                    new AssignPersonnelRequest.PersonnelItem("MEM_TREASURER", EventRole.EventTreasurer),
                    new AssignPersonnelRequest.PersonnelItem("MEM_MEMBER", EventRole.OrganizerMember)
            ));

            List<EventPersonnelResponse> result = eventService.assignPersonnel(EVENT_ID, request);

            assertEquals(3, result.size());
            verify(eventPersonnelRepository).deleteAllByEventId(EVENT_ID);
            verify(eventPersonnelRepository).saveAllAndFlush(any());
        }

        @Test
        @DisplayName("Rejects assigning multiple HeadOfOrganizer")
        void multipleHeadsRejected() {
            Event event = Event.builder().eventId(EVENT_ID).clanId(CLAN_ID).status(EventStatus.Draft).build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            AssignPersonnelRequest request = new AssignPersonnelRequest(List.of(
                    new AssignPersonnelRequest.PersonnelItem("MEM_1", EventRole.HeadOfOrganizer),
                    new AssignPersonnelRequest.PersonnelItem("MEM_2", EventRole.HeadOfOrganizer)
            ));

            assertThrows(BusinessRuleException.class, () -> eventService.assignPersonnel(EVENT_ID, request));
        }

        @Test
        @DisplayName("Rejects assigning multiple EventTreasurer")
        void multipleTreasurersRejected() {
            Event event = Event.builder().eventId(EVENT_ID).clanId(CLAN_ID).status(EventStatus.Draft).build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            AssignPersonnelRequest request = new AssignPersonnelRequest(List.of(
                    new AssignPersonnelRequest.PersonnelItem("MEM_1", EventRole.EventTreasurer),
                    new AssignPersonnelRequest.PersonnelItem("MEM_2", EventRole.EventTreasurer)
            ));

            assertThrows(BusinessRuleException.class, () -> eventService.assignPersonnel(EVENT_ID, request));
        }

        @Test
        @DisplayName("Rejects member from another clan")
        void foreignClanMemberRejected() {
            Event event = Event.builder().eventId(EVENT_ID).clanId(CLAN_ID).status(EventStatus.Draft).build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            when(genealogyQueryService.findMemberSummary("MEM_OTHER"))
                    .thenReturn(Optional.of(new MemberSummaryDto("MEM_OTHER", "Trần Khác Tộc", "CLAN_TRAN", "BR_2")));

            AssignPersonnelRequest request = new AssignPersonnelRequest(List.of(
                    new AssignPersonnelRequest.PersonnelItem("MEM_OTHER", EventRole.HeadOfOrganizer)
            ));

            assertThrows(BusinessRuleException.class, () -> eventService.assignPersonnel(EVENT_ID, request));
        }

        @Test
        @DisplayName("Rejects non-existent member")
        void memberNotFoundRejected() {
            Event event = Event.builder().eventId(EVENT_ID).clanId(CLAN_ID).status(EventStatus.Draft).build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            when(genealogyQueryService.findMemberSummary("MEM_404")).thenReturn(Optional.empty());

            AssignPersonnelRequest request = new AssignPersonnelRequest(List.of(
                    new AssignPersonnelRequest.PersonnelItem("MEM_404", EventRole.HeadOfOrganizer)
            ));

            assertThrows(ResourceNotFoundException.class, () -> eventService.assignPersonnel(EVENT_ID, request));
        }

        @Test
        @DisplayName("Rejects personnel changes when event is already closed")
        void closedEventRejected() {
            Event event = Event.builder().eventId(EVENT_ID).clanId(CLAN_ID).status(EventStatus.Closed).build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            AssignPersonnelRequest request = new AssignPersonnelRequest(List.of(
                    new AssignPersonnelRequest.PersonnelItem("MEM_1", EventRole.HeadOfOrganizer)
            ));

            assertThrows(BusinessRuleException.class, () -> eventService.assignPersonnel(EVENT_ID, request));
        }
    }

    @Nested
    @DisplayName("Query detail, list, and notifications")
    class Queries {

        @Test
        @DisplayName("Returns event detail with mapped personnel names")
        void eventDetail() {
            Event event = Event.builder()
                    .eventId(EVENT_ID)
                    .clanId(CLAN_ID)
                    .eventName("Lễ Chạp")
                    .status(EventStatus.Draft)
                    .build();
            when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

            EventPersonnel p = EventPersonnel.builder()
                    .eventId(EVENT_ID)
                    .memberId("MEM_1")
                    .eventRole(EventRole.HeadOfOrganizer)
                    .build();
            when(eventPersonnelRepository.findAllByEventId(EVENT_ID)).thenReturn(List.of(p));
            when(genealogyQueryService.findMemberSummaries(anyCollection()))
                    .thenReturn(Map.of("MEM_1", new MemberSummaryDto("MEM_1", "Nguyễn Văn A", CLAN_ID, "BR_1")));

            EventDetailResponse detail = eventService.getEventDetail(EVENT_ID);
            assertNotNull(detail);
            assertEquals(EVENT_ID, detail.eventId());
            assertEquals(1, detail.personnel().size());
            assertEquals("Nguyễn Văn A", detail.personnel().get(0).memberName());
            verify(genealogyQueryService, times(1)).findMemberSummaries(Set.of("MEM_1"));
            verify(genealogyQueryService, never()).findMemberSummary(anyString());
        }

        @Test
        @DisplayName("Returns event list with batch-loaded attendees and multi-role personnel without N+1")
        void listEvents() {
            Event event1 = Event.builder()
                    .eventId("EVT_1")
                    .clanId(CLAN_ID)
                    .eventName("Lễ Giỗ Tổ")
                    .status(EventStatus.Ongoing)
                    .maxCapacity(100)
                    .build();
            Event event2 = Event.builder()
                    .eventId("EVT_2")
                    .clanId(CLAN_ID)
                    .eventName("Hội Họ")
                    .status(EventStatus.Closed)
                    .maxCapacity(50)
                    .build();
            when(eventRepository.findAllByClanIdOrderByEventDatetimeDesc(CLAN_ID)).thenReturn(List.of(event1, event2));

            EventRepository.EventAttendeeCountProjection count1 = mock(EventRepository.EventAttendeeCountProjection.class);
            when(count1.getEventId()).thenReturn("EVT_1");
            when(count1.getTotalAttendees()).thenReturn(35L);
            when(eventRepository.sumActiveAttendeesByEventIdsAndClanId(List.of("EVT_1", "EVT_2"), CLAN_ID))
                    .thenReturn(List.of(count1));

            EventPersonnel p1 = EventPersonnel.builder()
                    .eventId("EVT_1")
                    .memberId("MEM_1")
                    .eventRole(EventRole.HeadOfOrganizer)
                    .isReadOnly(false)
                    .build();
            EventPersonnel p2 = EventPersonnel.builder()
                    .eventId("EVT_1")
                    .memberId("MEM_1")
                    .eventRole(EventRole.EventTreasurer)
                    .isReadOnly(false)
                    .build();
            EventPersonnel p3 = EventPersonnel.builder()
                    .eventId("EVT_2")
                    .memberId("MEM_2")
                    .eventRole(EventRole.OrganizerMember)
                    .isReadOnly(true)
                    .build();
            when(eventPersonnelRepository.findAllByEventIdIn(List.of("EVT_1", "EVT_2")))
                    .thenReturn(List.of(p1, p2, p3));
            when(genealogyQueryService.findMemberSummaries(Set.of("MEM_1", "MEM_2")))
                    .thenReturn(Map.of(
                            "MEM_1", new MemberSummaryDto("MEM_1", "Nguyễn Văn A", CLAN_ID, "BR_1"),
                            "MEM_2", new MemberSummaryDto("MEM_2", "Trần Thị B", CLAN_ID, "BR_2")
                    ));

            List<EventResponse> list = eventService.listEvents();
            assertEquals(2, list.size());

            EventResponse r1 = list.get(0);
            assertEquals("EVT_1", r1.eventId());
            assertEquals(35, r1.currentAttendees());
            assertEquals(65, r1.remainingSlots());
            assertEquals(2, r1.personnel().size());
            assertEquals("Nguyễn Văn A", r1.personnel().get(0).memberName());
            assertEquals(EventRole.HeadOfOrganizer, r1.personnel().get(0).eventRole());
            assertEquals(EventRole.EventTreasurer, r1.personnel().get(1).eventRole());

            EventResponse r2 = list.get(1);
            assertEquals("EVT_2", r2.eventId());
            assertEquals(0, r2.currentAttendees());
            assertEquals(50, r2.remainingSlots());
            assertEquals(1, r2.personnel().size());
            assertEquals("Trần Thị B", r2.personnel().get(0).memberName());
            assertTrue(r2.personnel().get(0).isReadOnly());

            // Anti-N+1 assertions
            verify(eventRepository, times(1)).sumActiveAttendeesByEventIdsAndClanId(List.of("EVT_1", "EVT_2"), CLAN_ID);
            verify(eventRepository, never()).sumActiveAttendeesByEventIdAndClanId(anyString(), anyString());
            verify(eventPersonnelRepository, times(1)).findAllByEventIdIn(List.of("EVT_1", "EVT_2"));
            verify(eventPersonnelRepository, never()).findAllByEventId(anyString());
            verify(genealogyQueryService, times(1)).findMemberSummaries(Set.of("MEM_1", "MEM_2"));
            verify(genealogyQueryService, never()).findMemberSummary(anyString());
        }

        @Test
        @DisplayName("Returns empty event list without running batch IN queries")
        void listEventsEmpty() {
            when(eventRepository.findAllByClanIdOrderByEventDatetimeDesc(CLAN_ID)).thenReturn(List.of());

            List<EventResponse> list = eventService.listEvents();
            assertTrue(list.isEmpty());
            verify(eventRepository, never()).sumActiveAttendeesByEventIdsAndClanId(anyCollection(), anyString());
            verify(eventPersonnelRepository, never()).findAllByEventIdIn(anyCollection());
            verify(genealogyQueryService, never()).findMemberSummaries(anyCollection());
        }

        @Test
        @DisplayName("Returns event notifications ordered by sentTime")
        void getEventNotifications() {
            when(eventRepository.existsByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(true);

            EventNotification notif = EventNotification.builder()
                    .notificationId("NTF_1")
                    .eventId(EVENT_ID)
                    .title("Thông báo mở đăng ký")
                    .contentChanges("Chi tiết mở đăng ký")
                    .sentTime(Instant.now())
                    .triggeredBy(ACCOUNT_ID)
                    .build();
            when(eventNotificationRepository.findAllByEventIdOrderBySentTimeDesc(EVENT_ID))
                    .thenReturn(List.of(notif));

            List<EventNotificationResponse> notifications = eventService.getEventNotifications(EVENT_ID);
            assertEquals(1, notifications.size());
            assertEquals("NTF_1", notifications.get(0).notificationId());
            assertEquals("Thông báo mở đăng ký", notifications.get(0).title());
        }

        @Test
        @DisplayName("getEventNotifications throws ResourceNotFoundException for non-existent event")
        void getEventNotificationsNotFound() {
            when(eventRepository.existsByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(false);

            assertThrows(ResourceNotFoundException.class, () -> eventService.getEventNotifications(EVENT_ID));
        }
    }

    @Test void reportAuthorizationPrecedesEventLookup() {
        doThrow(new org.springframework.security.access.AccessDeniedException("denied"))
                .when(tenantGuard).requireClan("ROLE_CLAN_HEAD", "ROLE_BRANCH_HEAD", "ROLE_MEMBER", "ROLE_ADMIN");
        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> eventService.getTransparencyReport(EVENT_ID));
        verifyNoInteractions(eventRepository);
    }

}
