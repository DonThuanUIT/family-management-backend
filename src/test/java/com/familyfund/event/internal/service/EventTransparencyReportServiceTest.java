package com.familyfund.event.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.mapper.EventMapper;
import com.familyfund.event.internal.repository.EventNotificationRepository;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.EventTaskRepository;
import com.familyfund.event.internal.util.EventIdGenerator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("US-14 EventTransparencyReport Unit Tests")
@Tag("unit")
class EventTransparencyReportServiceTest {

    private static final String CLAN_ID = "CLAN_US14";
    private static final String EVENT_ID = "EVT_US14_01";

    @Mock
    private EventRepository eventRepository;
    @Mock
    private EventPersonnelRepository eventPersonnelRepository;
    @Mock
    private EventNotificationRepository eventNotificationRepository;
    @Mock
    private EventIdGenerator eventIdGenerator;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private GenealogyQueryService genealogyQueryService;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private EventTaskRepository eventTaskRepository;

    @Mock
    private com.familyfund.core.tenant.AuthenticatedTenantGuard tenantGuard;
    private EventServiceImpl eventService;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);
        EventMapper mapper = Mappers.getMapper(EventMapper.class);
        eventService = new EventServiceImpl(
                eventRepository,
                eventPersonnelRepository,
                eventNotificationRepository,
                mapper,
                eventIdGenerator,
                currentUserProvider,
                genealogyQueryService,
                eventPublisher,
                eventTaskRepository, tenantGuard
        );
        org.mockito.Mockito.lenient().when(tenantGuard.requireClan("ROLE_CLAN_HEAD", "ROLE_BRANCH_HEAD", "ROLE_MEMBER", "ROLE_ADMIN")).thenReturn(CLAN_ID);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("Surplus scenario: aggregates cash, in-kind converted value, itemized actual expenses and surplus")
    void getTransparencyReport_surplus() {
        Instant eventTime = Instant.parse("2026-04-20T08:00:00Z");
        Event event = Event.builder()
                .eventId(EVENT_ID)
                .clanId(CLAN_ID)
                .eventName("Đại Lễ Giỗ Tổ 2026")
                .eventDatetime(eventTime)
                .location("Từ đường họ Nguyễn")
                .estimatedBudget(new BigDecimal("50000000.00"))
                .status(EventStatus.Ongoing)
                .build();
        when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

        EventRepository.EventContributionSummaryProjection contribProj =
                mock(EventRepository.EventContributionSummaryProjection.class);
        when(contribProj.getTotalCashAmount()).thenReturn(new BigDecimal("35000000.00"));
        when(contribProj.getCashDirectAmount()).thenReturn(new BigDecimal("15000000.00"));
        when(contribProj.getBankTransferAmount()).thenReturn(new BigDecimal("20000000.00"));
        when(contribProj.getCashContributionCount()).thenReturn(12);
        when(contribProj.getTotalInKindConvertedValue()).thenReturn(new BigDecimal("8000000.00"));
        when(contribProj.getInKindContributionCount()).thenReturn(3);
        when(eventRepository.aggregateContributionsByEventId(EVENT_ID)).thenReturn(contribProj);

        EventTaskRepository.ActualExpenseDetailProjection exp1 = mock(EventTaskRepository.ActualExpenseDetailProjection.class);
        when(exp1.getSettlementVoucherId()).thenReturn("STL_001");
        when(exp1.getAdvanceVoucherId()).thenReturn("ADV_001");
        when(exp1.getTaskId()).thenReturn("TSK_001");
        when(exp1.getTaskName()).thenReturn("Đặt 25 mâm cỗ");
        when(exp1.getRecipientMemberId()).thenReturn("MEM_001");
        when(exp1.getRecipientMemberName()).thenReturn("Nguyễn Văn B");
        when(exp1.getAdvanceAmount()).thenReturn(new BigDecimal("20000000.00"));
        when(exp1.getActualExpenseAmount()).thenReturn(new BigDecimal("19500000.00"));
        when(exp1.getDifferenceAmount()).thenReturn(new BigDecimal("-500000.00"));
        when(exp1.getStatus()).thenReturn("Settled");
        when(exp1.getExpenseNotes()).thenReturn("Hóa đơn nhà hàng Hương Sen");
        when(exp1.getInvoiceAttachmentUrl()).thenReturn("https://storage.test/inv1.jpg");
        when(exp1.getSettledAt()).thenReturn(Instant.parse("2026-04-21T10:00:00Z"));

        EventTaskRepository.ActualExpenseDetailProjection exp2 = mock(EventTaskRepository.ActualExpenseDetailProjection.class);
        when(exp2.getSettlementVoucherId()).thenReturn("STL_002");
        when(exp2.getAdvanceVoucherId()).thenReturn("ADV_002");
        when(exp2.getTaskId()).thenReturn("TSK_002");
        when(exp2.getTaskName()).thenReturn("Thuê âm thanh ánh sáng");
        when(exp2.getRecipientMemberId()).thenReturn("MEM_002");
        when(exp2.getRecipientMemberName()).thenReturn("Trần Thị C");
        when(exp2.getAdvanceAmount()).thenReturn(new BigDecimal("5000000.00"));
        when(exp2.getActualExpenseAmount()).thenReturn(new BigDecimal("5500000.00"));
        when(exp2.getDifferenceAmount()).thenReturn(new BigDecimal("500000.00"));
        when(exp2.getStatus()).thenReturn("Valid");
        when(exp2.getExpenseNotes()).thenReturn("Phát sinh thêm micro");
        when(exp2.getInvoiceAttachmentUrl()).thenReturn("https://storage.test/inv2.jpg");
        when(exp2.getSettledAt()).thenReturn(Instant.parse("2026-04-21T11:00:00Z"));

        when(eventTaskRepository.findActualExpenseDetailsByEventId(EVENT_ID)).thenReturn(List.of(exp1, exp2));

        EventTaskRepository.PendingExpenseSummaryProjection pendingProj =
                mock(EventTaskRepository.PendingExpenseSummaryProjection.class);
        when(pendingProj.getPendingExpenseAmount()).thenReturn(new BigDecimal("1200000.00"));
        when(pendingProj.getPendingExpenseCount()).thenReturn(1);
        when(eventTaskRepository.summarizePendingExpensesByEventId(EVENT_ID)).thenReturn(pendingProj);

        EventTransparencyReportResponse report = eventService.getTransparencyReport(" " + EVENT_ID + " ");

        assertThat(report.eventId()).isEqualTo(EVENT_ID);
        assertThat(report.readOnly()).isTrue();
        assertThat(report.isEventClosed()).isFalse();
        assertThat(report.totalCashContribution()).isEqualByComparingTo("35000000.00");
        assertThat(report.cashDirectAmount()).isEqualByComparingTo("15000000.00");
        assertThat(report.bankTransferAmount()).isEqualByComparingTo("20000000.00");
        assertThat(report.cashContributionCount()).isEqualTo(12);
        assertThat(report.totalInKindConvertedValue()).isEqualByComparingTo("8000000.00");
        assertThat(report.inKindContributionCount()).isEqualTo(3);
        assertThat(report.totalRevenueValue()).isEqualByComparingTo("43000000.00");

        assertThat(report.totalActualExpense()).isEqualByComparingTo("25000000.00");
        assertThat(report.actualExpenseCount()).isEqualTo(2);
        assertThat(report.pendingExpenseAmount()).isEqualByComparingTo("1200000.00");
        assertThat(report.pendingExpenseCount()).isEqualTo(1);

        // Cash surplus = 35M - 25M = +10M; Total surplus = 43M - 25M = +18M
        assertThat(report.surplusOrDeficit()).isEqualByComparingTo("10000000.00");
        assertThat(report.balanceStatus()).isEqualTo("SURPLUS");
        assertThat(report.totalSurplusOrDeficit()).isEqualByComparingTo("18000000.00");
        assertThat(report.totalBalanceStatus()).isEqualTo("SURPLUS");
        assertThat(report.isSurplus()).isTrue();
        assertThat(report.isDeficit()).isFalse();

        assertThat(report.actualExpenses()).hasSize(2);
        assertThat(report.actualExpenses().get(0).settlementVoucherId()).isEqualTo("STL_001");
        assertThat(report.actualExpenses().get(1).recipientMemberName()).isEqualTo("Trần Thị C");
    }

    @Test
    @DisplayName("Deficit scenario on closed event: cash revenue less than actual expenses")
    void getTransparencyReport_deficitOnClosedEvent() {
        Instant closedAt = Instant.parse("2026-04-25T17:00:00Z");
        Event event = Event.builder()
                .eventId(EVENT_ID)
                .clanId(CLAN_ID)
                .eventName("Lễ Khánh Thành Nhà Thờ Họ")
                .status(EventStatus.Closed)
                .closedAt(closedAt)
                .build();
        when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));

        EventRepository.EventContributionSummaryProjection contribProj =
                mock(EventRepository.EventContributionSummaryProjection.class);
        when(contribProj.getTotalCashAmount()).thenReturn(new BigDecimal("10000000.00"));
        when(contribProj.getCashDirectAmount()).thenReturn(new BigDecimal("10000000.00"));
        when(contribProj.getBankTransferAmount()).thenReturn(BigDecimal.ZERO);
        when(contribProj.getCashContributionCount()).thenReturn(4);
        when(contribProj.getTotalInKindConvertedValue()).thenReturn(new BigDecimal("2000000.00"));
        when(contribProj.getInKindContributionCount()).thenReturn(1);
        when(eventRepository.aggregateContributionsByEventId(EVENT_ID)).thenReturn(contribProj);

        EventTaskRepository.ActualExpenseDetailProjection exp = mock(EventTaskRepository.ActualExpenseDetailProjection.class);
        when(exp.getSettlementVoucherId()).thenReturn("STL_999");
        when(exp.getAdvanceVoucherId()).thenReturn("ADV_999");
        when(exp.getTaskId()).thenReturn("TSK_999");
        when(exp.getTaskName()).thenReturn("Sửa mái ngói từ đường");
        when(exp.getAdvanceAmount()).thenReturn(new BigDecimal("15000000.00"));
        when(exp.getActualExpenseAmount()).thenReturn(new BigDecimal("14000000.00"));
        when(exp.getDifferenceAmount()).thenReturn(new BigDecimal("-1000000.00"));
        when(exp.getStatus()).thenReturn("Settled");
        when(eventTaskRepository.findActualExpenseDetailsByEventId(EVENT_ID)).thenReturn(List.of(exp));
        when(eventTaskRepository.summarizePendingExpensesByEventId(EVENT_ID)).thenReturn(null);

        EventTransparencyReportResponse report = eventService.getTransparencyReport(EVENT_ID);

        assertThat(report.readOnly()).isTrue();
        assertThat(report.isEventClosed()).isTrue();
        assertThat(report.closedAt()).isEqualTo(closedAt);
        assertThat(report.surplusOrDeficit()).isEqualByComparingTo("-4000000.00");
        assertThat(report.balanceStatus()).isEqualTo("DEFICIT");
        assertThat(report.totalSurplusOrDeficit()).isEqualByComparingTo("-2000000.00");
        assertThat(report.totalBalanceStatus()).isEqualTo("DEFICIT");
        assertThat(report.isSurplus()).isFalse();
        assertThat(report.isDeficit()).isTrue();
    }

    @Test
    @DisplayName("Balanced zero scenario: returns zeros and BALANCED when no contributions or expenses exist")
    void getTransparencyReport_balancedEmpty() {
        Event event = Event.builder()
                .eventId(EVENT_ID)
                .clanId(CLAN_ID)
                .eventName("Họp mặt đầu năm")
                .status(EventStatus.Draft)
                .build();
        when(eventRepository.findByEventIdAndClanId(EVENT_ID, CLAN_ID)).thenReturn(Optional.of(event));
        when(eventRepository.aggregateContributionsByEventId(EVENT_ID)).thenReturn(null);
        when(eventTaskRepository.findActualExpenseDetailsByEventId(EVENT_ID)).thenReturn(List.of());
        when(eventTaskRepository.summarizePendingExpensesByEventId(EVENT_ID)).thenReturn(null);

        EventTransparencyReportResponse report = eventService.getTransparencyReport(EVENT_ID);

        assertThat(report.readOnly()).isTrue();
        assertThat(report.totalCashContribution()).isEqualByComparingTo("0");
        assertThat(report.totalInKindConvertedValue()).isEqualByComparingTo("0");
        assertThat(report.totalActualExpense()).isEqualByComparingTo("0");
        assertThat(report.surplusOrDeficit()).isEqualByComparingTo("0");
        assertThat(report.balanceStatus()).isEqualTo("BALANCED");
        assertThat(report.isSurplus()).isFalse();
        assertThat(report.isDeficit()).isFalse();
        assertThat(report.actualExpenses()).isEmpty();
    }

    @Test
    @DisplayName("Throws BadRequestException on blank eventId and ResourceNotFoundException when missing or cross-clan")
    void getTransparencyReport_validationErrors() {
        assertThatThrownBy(() -> eventService.getTransparencyReport("  "))
                .isInstanceOf(BadRequestException.class);

        when(eventRepository.findByEventIdAndClanId("MISSING", CLAN_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> eventService.getTransparencyReport("MISSING"))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
