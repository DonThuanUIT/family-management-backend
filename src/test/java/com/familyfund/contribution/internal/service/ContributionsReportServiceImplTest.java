package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.api.dto.ConversionMethod;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;
import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.entity.CashContribution;
import com.familyfund.contribution.internal.entity.Contribution;
import com.familyfund.contribution.internal.entity.InKindContribution;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.contribution.internal.repository.ContributionRepository;
import com.familyfund.contribution.internal.repository.InKindContributionRepository;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.BranchSummaryDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of {@link ContributionsReportServiceImpl} (US-68): tenant scoping, the filters, the row mapping
 * (cash vs in-kind columns) and the totals.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class ContributionsReportServiceImplTest {

    private static final String CLAN = "CLAN_RPT_68";
    private static final String EVENT = "EVT_RPT_68";
    private static final String MEMBER = "MEM_RPT_68";
    private static final String BRANCH = "BR_RPT_68";
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);

    @Mock
    private ContributionRepository contributionRepository;
    @Mock
    private CashContributionRepository cashContributionRepository;
    @Mock
    private InKindContributionRepository inKindContributionRepository;
    @Mock
    private GenealogyQueryService genealogyQueryService;
    @Mock
    private EventQueryService eventQueryService;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private ContributionsReportExportService exportService;

    @InjectMocks
    private ContributionsReportServiceImpl service;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN);
        lenient().when(eventQueryService.findEventIdsByClan(CLAN)).thenReturn(List.of(EVENT));
        lenient().when(eventQueryService.findEventNamesByIds(any())).thenReturn(Map.of(EVENT, "Giỗ Tổ 2026"));
        lenient().when(eventQueryService.findEventSummary(EVENT)).thenReturn(Optional.of(
                new EventSummaryDto(EVENT, CLAN, "Giỗ Tổ 2026", null, null)));
        lenient().when(genealogyQueryService.findAllBranchesByClanId(CLAN)).thenReturn(List.of(
                new BranchSummaryDto(BRANCH, CLAN, "Chi Một", 2, null, null)));
        // Default caller: clan head, so the whole clan is visible unless a test says otherwise.
        lenient().when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Contribution cashContribution(String id) {
        return Contribution.builder()
                .contributionId(id).eventId(EVENT).payerMemberId(MEMBER)
                .contributionDate(Instant.parse("2026-03-10T02:00:00Z"))
                .contributionType(ContributionType.Cash)
                .totalMonetaryValue(new BigDecimal("2000000.00"))
                .build();
    }

    private Contribution inKindContribution(String id) {
        return Contribution.builder()
                .contributionId(id).eventId(EVENT).payerMemberId(MEMBER)
                .contributionDate(Instant.parse("2026-03-11T02:00:00Z"))
                .contributionType(ContributionType.InKind)
                .totalMonetaryValue(new BigDecimal("1500000.00"))
                .build();
    }

    private CashContribution cash(String id) {
        return CashContribution.builder()
                .contributionId(id).amount(new BigDecimal("2000000.00"))
                .paymentMethod(PaymentMethod.BankTransfer).receiptNumber("PT-20260310-AAAAAA")
                .build();
    }

    private InKindContribution inKind(String id) {
        return InKindContribution.builder()
                .contributionId(id).itemName("Mâm cỗ mặn").quantity(new BigDecimal("3.00")).unit("mâm")
                .estimatedValue(new BigDecimal("1400000.00"))
                .convertedMonetaryValue(new BigDecimal("1500000.00"))
                .conversionMethod(ConversionMethod.BtcBenchmark)
                .processingStatus(InKindProcessingStatus.Consumed)
                .receiptNumber("PT-20260311-BBBBBB")
                .build();
    }

    private void stubPage(List<Contribution> content) {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(content, PageRequest.of(0, 20), content.size()));
        when(genealogyQueryService.findMemberSummaries(any()))
                .thenReturn(Map.of(MEMBER, new MemberSummaryDto(MEMBER, "Nguyễn Văn An", CLAN, BRANCH)));
    }

    // ------------------------------------------------------------------ rows

    @Test
    @DisplayName("a cash row carries the cash columns and no in-kind columns")
    void mapsCashRow() {
        stubPage(List.of(cashContribution("CTB_1")));
        when(cashContributionRepository.findAllById(any())).thenReturn(List.of(cash("CTB_1")));
        when(inKindContributionRepository.findAllById(any())).thenReturn(List.of());
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(java.util.List.<Object[]>of(new Object[]{ContributionType.Cash, 1L, new BigDecimal("2000000.00")}));

        ContributionsReportResponse response = service.getContributionsList(null, FROM, TO, null, null, 0, 20);

        var row = response.rows().getFirst();
        assertThat(row.contributionId()).isEqualTo("CTB_1");
        assertThat(row.memberFullName()).isEqualTo("Nguyễn Văn An");
        assertThat(row.eventName()).isEqualTo("Giỗ Tổ 2026");
        assertThat(row.branchId()).isEqualTo(BRANCH);
        assertThat(row.branchName()).isEqualTo("Chi Một");
        assertThat(row.contributionType()).isEqualTo(ContributionType.Cash);
        assertThat(row.cashAmount()).isEqualByComparingTo("2000000.00");
        assertThat(row.paymentMethod()).isEqualTo("BankTransfer");
        assertThat(row.receiptNumber()).isEqualTo("PT-20260310-AAAAAA");
        assertThat(row.itemName()).isNull();
        assertThat(row.quantity()).isNull();
        assertThat(row.unit()).isNull();
        assertThat(row.inKindStatus()).isNull();
        assertThat(row.totalMonetaryValue()).isEqualByComparingTo("2000000.00");
    }

    @Test
    @DisplayName("an in-kind row carries quantity, unit, converted value and the processing status")
    void mapsInKindRow() {
        stubPage(List.of(inKindContribution("CTB_2")));
        when(cashContributionRepository.findAllById(any())).thenReturn(List.of());
        when(inKindContributionRepository.findAllById(any())).thenReturn(List.of(inKind("CTB_2")));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(
                        new Object[]{ContributionType.Cash, 0L, BigDecimal.ZERO},
                        new Object[]{ContributionType.InKind, 1L, new BigDecimal("1500000.00")}));

        var row = service.getContributionsList(null, null, null, null, null, 0, 20).rows().getFirst();

        assertThat(row.contributionType()).isEqualTo(ContributionType.InKind);
        assertThat(row.cashAmount()).isNull();
        assertThat(row.paymentMethod()).isNull();
        assertThat(row.itemName()).isEqualTo("Mâm cỗ mặn");
        assertThat(row.quantity()).isEqualByComparingTo("3.00");
        assertThat(row.unit()).isEqualTo("mâm");
        assertThat(row.estimatedValue()).isEqualByComparingTo("1400000.00");
        assertThat(row.convertedMonetaryValue()).isEqualByComparingTo("1500000.00");
        assertThat(row.conversionMethod()).isEqualTo("BtcBenchmark");
        assertThat(row.inKindStatus()).isEqualTo("Consumed");
        assertThat(row.receiptNumber()).isEqualTo("PT-20260311-BBBBBB");
        assertThat(row.totalMonetaryValue()).isEqualByComparingTo("1500000.00");
    }

    @Test
    @DisplayName("a missing member or event name degrades to a readable placeholder instead of null")
    void fallsBackWhenNamesAreMissing() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(cashContribution("CTB_3")), PageRequest.of(0, 20), 1));
        when(cashContributionRepository.findAllById(any())).thenReturn(List.of(cash("CTB_3")));
        when(inKindContributionRepository.findAllById(any())).thenReturn(List.of());
        when(genealogyQueryService.findMemberSummaries(any())).thenReturn(Map.of());
        when(eventQueryService.findEventNamesByIds(any())).thenReturn(Map.of());
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        var row = service.getContributionsList(null, null, null, null, null, 0, 20).rows().getFirst();

        assertThat(row.memberFullName()).isEqualTo("Thành viên " + MEMBER);
        assertThat(row.eventName()).isEqualTo("Sự kiện " + EVENT);
        assertThat(row.branchId()).isNull();
        assertThat(row.branchName()).isNull();
    }

    // ------------------------------------------------------------------ summary

    @Test
    @DisplayName("the summary sums cash and in-kind and totals both")
    void summarizesTotals() {
        stubPage(List.of(cashContribution("CTB_1")));
        when(cashContributionRepository.findAllById(any())).thenReturn(List.of(cash("CTB_1")));
        when(inKindContributionRepository.findAllById(any())).thenReturn(List.of());
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(
                        new Object[]{ContributionType.Cash, 4L, new BigDecimal("9000000.00")},
                        new Object[]{ContributionType.InKind, 2L, new BigDecimal("3000000.00")}));

        var summary = service.getContributionsList(null, null, null, null, null, 0, 20).summary();

        assertThat(summary.contributionCount()).isEqualTo(6);
        assertThat(summary.cashCount()).isEqualTo(4);
        assertThat(summary.inKindCount()).isEqualTo(2);
        assertThat(summary.cashTotal()).isEqualByComparingTo("9000000.00");
        assertThat(summary.inKindTotal()).isEqualByComparingTo("3000000.00");
        assertThat(summary.grandTotal()).isEqualByComparingTo("12000000.00");
    }

    @Test
    @DisplayName("an empty filter result reports zero totals, not nulls")
    void emptyReportHasZeroTotals() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        var response = service.getContributionsList(null, null, null, null, null, 0, 20);

        assertThat(response.rows()).isEmpty();
        assertThat(response.summary().grandTotal()).isEqualByComparingTo("0");
        assertThat(response.summary().contributionCount()).isZero();
        verifyNoInteractions(cashContributionRepository, inKindContributionRepository);
    }

    // ------------------------------------------------------------------ filters

    @Test
    @DisplayName("an event filter of another clan answers 404, never leaks rows")
    void rejectsForeignEvent() {
        when(eventQueryService.findEventSummary("EVT_FOREIGN")).thenReturn(Optional.of(
                new EventSummaryDto("EVT_FOREIGN", "CLAN_OTHER", "Sự kiện khác", null, null)));

        assertThatThrownBy(() -> service.getContributionsList("EVT_FOREIGN", null, null, null, null, 0, 20))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(contributionRepository, never()).searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    @DisplayName("an unknown event answers 404")
    void rejectsUnknownEvent() {
        when(eventQueryService.findEventSummary("EVT_MISSING")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getContributionsList("EVT_MISSING", null, null, null, null, 0, 20))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("an unknown contribution type answers 400")
    void rejectsUnknownType() {
        assertThatThrownBy(() -> service.getContributionsList(null, null, null, "Barter", null, 0, 20))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cash");
    }

    @Test
    @DisplayName("the type filter is case-insensitive and forwarded to the query")
    void typeFilterIsCaseInsensitive() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), eq(ContributionType.InKind), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), eq(ContributionType.InKind), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        var response = service.getContributionsList(null, null, null, "inkind", null, 0, 20);

        assertThat(response.filters().type()).isEqualTo("InKind");
    }

    @Test
    @DisplayName("from after to answers 400")
    void rejectsInvertedDateRange() {
        assertThatThrownBy(() -> service.getContributionsList(null, TO, FROM, null, null, 0, 20))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("'from'");
        verifyNoInteractions(contributionRepository);
    }

    @Test
    @DisplayName("the date range is expanded to whole days in the clan timezone")
    void expandsDateRange() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), eq(Instant.parse("2025-12-31T17:00:00Z")),
                eq(Instant.parse("2026-12-31T17:00:00Z")), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), eq(Instant.parse("2025-12-31T17:00:00Z")),
                eq(Instant.parse("2026-12-31T17:00:00Z")), anyBoolean(), any()))
                .thenReturn(List.of());

        service.getContributionsList(null, FROM, TO, null, null, 0, 20);

        verify(contributionRepository).searchForReport(any(), anyBoolean(), any(), eq(Instant.parse("2025-12-31T17:00:00Z")),
                eq(Instant.parse("2026-12-31T17:00:00Z")), anyBoolean(), any(), any(Pageable.class));
    }

    @Test
    @DisplayName("a branch filter narrows the query to that branch's members")
    void branchFilterUsesBranchMembers() {
        when(genealogyQueryService.getAllMemberIdsByBranch(CLAN, BRANCH)).thenReturn(List.of(MEMBER));
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), eq(true), eq(Set.of(MEMBER)), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), eq(true), eq(Set.of(MEMBER))))
                .thenReturn(List.of());

        service.getContributionsList(null, null, null, null, BRANCH, 0, 20);

        verify(contributionRepository).searchForReport(any(), anyBoolean(), any(), any(), any(), eq(true),
                eq(Set.of(MEMBER)), any(Pageable.class));
    }

    @Test
    @DisplayName("a branch without members short-circuits to an empty report without querying contributions")
    void branchWithoutMembersShortCircuits() {
        when(genealogyQueryService.getAllMemberIdsByBranch(CLAN, BRANCH)).thenReturn(List.of());

        var response = service.getContributionsList(null, null, null, null, BRANCH, 0, 20);

        assertThat(response.rows()).isEmpty();
        assertThat(response.summary().grandTotal()).isEqualByComparingTo("0");
        verify(contributionRepository, never()).searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    @DisplayName("a clan without events short-circuits to an empty report")
    void clanWithoutEventsShortCircuits() {
        when(eventQueryService.findEventIdsByClan(CLAN)).thenReturn(List.of());

        var response = service.getContributionsList(null, null, null, null, null, 0, 20);

        assertThat(response.rows()).isEmpty();
        verify(contributionRepository, never()).searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    @DisplayName("the tenant's event ids are always applied, so another clan's rows cannot appear")
    void scopesByTenantEvents() {
        when(contributionRepository.searchForReport(eq(List.of(EVENT)), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(eq(List.of(EVENT)), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        service.getContributionsList(null, null, null, null, null, 0, 20);

        verify(contributionRepository).searchForReport(eq(List.of(EVENT)), anyBoolean(), any(), any(), any(), anyBoolean(),
                any(), any(Pageable.class));
        verify(eventQueryService, never()).findEventSummary(anyString());
    }

    @Test
    @DisplayName("pagination metadata mirrors the page that was queried")
    void returnsPaginationMetadata() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(2, 5), 12));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        var page = service.getContributionsList(null, null, null, null, null, 2, 5).page();

        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(5);
        assertThat(page.totalElements()).isEqualTo(12);
        assertThat(page.totalPages()).isEqualTo(3);
    }

    @Test
    @DisplayName("the response echoes the applied filters")
    void echoesFilters() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        var filters = service.getContributionsList(EVENT, FROM, TO, "Cash", null, 0, 20).filters();

        assertThat(filters.eventId()).isEqualTo(EVENT);
        assertThat(filters.from()).isEqualTo(FROM);
        assertThat(filters.to()).isEqualTo(TO);
        assertThat(filters.type()).isEqualTo("Cash");
        assertThat(filters.branchId()).isNull();
    }

    @Test
    @DisplayName("generatedAt is stamped so the exported report has a header time")
    void stampsGeneratedAt() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        assertThat(service.getContributionsList(null, null, null, null, null, 0, 20).generatedAt()).isNotNull();
    }

    @Test
    @DisplayName("a page larger than the data returns empty rows but keeps the totals")
    void emptyPageKeepsTotals() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(9, 20), 190));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(java.util.List.<Object[]>of(new Object[]{ContributionType.Cash, 190L, new BigDecimal("190000000.00")}));

        var response = service.getContributionsList(null, null, null, null, null, 9, 20);

        assertThat(response.rows()).isEmpty();
        assertThat(response.summary().cashTotal()).isEqualByComparingTo("190000000.00");
        assertThat(response.page().totalElements()).isEqualTo(190);
    }

    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export: renders every row of the filtered set, not just the first page")
    void exportRendersWholeFilteredSet() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(cashContribution("CTB_0001")), PageRequest.of(0, 500), 1));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(java.util.List.<Object[]>of(new Object[]{ContributionType.Cash, 1L, new BigDecimal("2000000.00")}));
        when(cashContributionRepository.findAllById(any())).thenReturn(List.of(cash("CTB_0001")));
        when(exportService.export(any(), any())).thenReturn(
                new ContributionsReportExportFile(new byte[]{1, 2, 3}, "bao-cao-dong-gop.xlsx", "application/x-xlsx"));

        var file = service.exportContributionsList(null, null, null, null, null, "xlsx");

        assertThat(file.filename()).isEqualTo("bao-cao-dong-gop.xlsx");
        var captor = ArgumentCaptor.forClass(ContributionsReportResponse.class);
        verify(exportService).export(captor.capture(), eq("xlsx"));
        assertThat(captor.getValue().rows()).hasSize(1);
        assertThat(captor.getValue().rows().get(0).memberId()).isEqualTo(MEMBER);
        // the file is a single logical page even though it was assembled from several queries
        assertThat(captor.getValue().page().totalElements()).isEqualTo(1);
    }

    @Test
    @DisplayName("export: pages through the data set (500 rows at a time) to cover more than one page")
    void exportPagesThroughDataSet() {
        List<Contribution> firstPage = java.util.stream.IntStream.range(0, 500)
                .mapToObj(i -> cashContribution(String.format("CTB_A%04d", i))).toList();
        List<Contribution> secondPage = java.util.stream.IntStream.range(0, 120)
                .mapToObj(i -> cashContribution(String.format("CTB_B%04d", i))).toList();
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(firstPage, PageRequest.of(0, 500), 620))
                .thenReturn(new PageImpl<>(secondPage, PageRequest.of(1, 500), 620));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(java.util.List.<Object[]>of(new Object[]{ContributionType.Cash, 620L, new BigDecimal("1240000000.00")}));
        when(cashContributionRepository.findAllById(any())).thenReturn(List.of());
        when(exportService.export(any(), any())).thenReturn(
                new ContributionsReportExportFile(new byte[]{1}, "f.xlsx", "application/x-xlsx"));

        service.exportContributionsList(null, null, null, null, null, "xlsx");

        var captor = ArgumentCaptor.forClass(ContributionsReportResponse.class);
        verify(exportService).export(captor.capture(), eq("xlsx"));
        assertThat(captor.getValue().rows()).hasSize(620);
        verify(contributionRepository, times(2)).searchForReport(
                any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class));
    }

    @Test
    @DisplayName("export: refuses to render more than 10 000 rows instead of silently truncating")
    void exportRejectsOversizedReport() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 500), 12_000));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.exportContributionsList(null, null, null, null, null, "pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("vượt giới hạn xuất");
        verify(exportService, never()).export(any(), any());
    }

    @Test
    @DisplayName("export: an invalid format is rejected before any query runs")
    void exportValidatesFormatFirst() {
        assertThatThrownBy(() -> service.exportContributionsList(null, null, null, null, null, "docx"))
                .isInstanceOf(BadRequestException.class);

        verifyNoInteractions(contributionRepository);
        verify(exportService, never()).export(any(), any());
    }

    // ------------------------------------------------------------------ visibility scope

    @Test
    @DisplayName("a branch head only sees the members of the branches they represent")
    void branchHeadScopesToManagedBranches() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_HEAD"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_HEAD")).thenReturn(List.of(BRANCH));
        when(genealogyQueryService.getAllMemberIdsByBranch(CLAN, BRANCH)).thenReturn(List.of("MEM_HEAD", MEMBER));
        when(genealogyQueryService.findMemberSummary("MEM_HEAD"))
                .thenReturn(Optional.of(new MemberSummaryDto("MEM_HEAD", "Trưởng Chi", CLAN, BRANCH)));
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), eq(true),
                eq(Set.of("MEM_HEAD", MEMBER)), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), eq(true),
                eq(Set.of("MEM_HEAD", MEMBER)))).thenReturn(List.of());

        service.getContributionsList(null, null, null, null, null, 0, 20);

        verify(contributionRepository).searchForReport(any(), anyBoolean(), any(), any(), any(), eq(true),
                eq(Set.of("MEM_HEAD", MEMBER)), any(Pageable.class));
    }

    @Test
    @DisplayName("a branch head asking for another branch is denied")
    void branchHeadCannotReadForeignBranch() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_HEAD"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_HEAD")).thenReturn(List.of(BRANCH));
        when(genealogyQueryService.getAllMemberIdsByBranch(CLAN, BRANCH)).thenReturn(List.of("MEM_HEAD"));
        when(genealogyQueryService.findMemberSummary("MEM_HEAD"))
                .thenReturn(Optional.of(new MemberSummaryDto("MEM_HEAD", "Trưởng Chi", CLAN, BRANCH)));
        when(genealogyQueryService.getAllMemberIdsByBranch(CLAN, "BR_OTHER")).thenReturn(List.of("MEM_OTHER"));

        assertThatThrownBy(() -> service.getContributionsList(null, null, null, null, "BR_OTHER", 0, 20))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("an account without a member profile cannot read the report")
    void callerWithoutMemberProfileIsDenied() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getContributionsList(null, null, null, null, null, 0, 20))
                .isInstanceOf(AccessDeniedException.class);
        verify(contributionRepository, never()).searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    @DisplayName("a branch head of a branch without members gets an empty report")
    void branchHeadWithoutBranchesGetsEmptyReport() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_HEAD"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_HEAD")).thenReturn(List.of());
        when(genealogyQueryService.findMemberSummary("MEM_HEAD")).thenReturn(Optional.empty());

        var response = service.getContributionsList(null, null, null, null, null, 0, 20);

        assertThat(response.rows()).isEmpty();
        assertThat(response.summary().grandTotal()).isEqualByComparingTo("0");
        verify(contributionRepository, never()).searchForReport(any(), anyBoolean(), any(), any(), any(), anyBoolean(), any(), any());
    }

    /** Guards the sentinel contract: the unfiltered query must never pass a real member id. */
    @Test
    @DisplayName("an unfiltered report binds the sentinel member id, never a real one")
    void unfilteredReportBindsSentinel() {
        when(contributionRepository.searchForReport(any(), anyBoolean(), any(), any(), any(), eq(false),
                eq(List.of(ContributionsReportServiceImpl.NO_MEMBER_FILTER)), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        when(contributionRepository.summarizeForReport(any(), anyBoolean(), any(), any(), any(), eq(false),
                eq(List.of(ContributionsReportServiceImpl.NO_MEMBER_FILTER))))
                .thenReturn(List.of());

        service.getContributionsList(null, null, null, null, null, 0, 20);

        verify(contributionRepository).searchForReport(any(), anyBoolean(), any(), any(), any(), eq(false),
                eq(List.of(ContributionsReportServiceImpl.NO_MEMBER_FILTER)), any(Pageable.class));
        verify(genealogyQueryService, never()).getAllMemberIdsByBranch(anyString(), anyString());
    }
}
