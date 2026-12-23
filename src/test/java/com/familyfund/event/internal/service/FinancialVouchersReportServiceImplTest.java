package com.familyfund.event.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.TabularReportExporter;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.dto.response.FinancialVoucherRow;
import com.familyfund.event.internal.dto.response.FinancialVouchersReportResponse;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.FinancialVoucherReportRepository;
import com.familyfund.event.internal.repository.FinancialVoucherReportRepository.FinancialVoucherProjection;
import com.familyfund.event.internal.repository.FinancialVoucherReportRepository.IncomeProjection;
import com.familyfund.event.internal.security.EventSecurity;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests of {@link FinancialVouchersReportServiceImpl} (US-70): gom ba loại chứng từ, suy ra trạng thái tất toán, và
 * cân đối thu — chi theo đúng công thức của US-14.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class FinancialVouchersReportServiceImplTest {

    private static final String CLAN = "CLAN_70";
    private static final String EVENT = "EVT_70";

    @Mock
    private FinancialVoucherReportRepository financialVoucherReportRepository;
    @Mock
    private EventRepository eventRepository;
    @Mock
    private TabularReportExporter reportExporter;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private EventSecurity eventSecurity;
    @Mock
    private GenealogyQueryService genealogyQueryService;

    @InjectMocks
    private FinancialVouchersReportServiceImpl service;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN);
        lenient().when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        lenient().when(eventRepository.findByEventIdAndClanId(EVENT, CLAN)).thenReturn(Optional.of(event()));
        lenient().when(financialVoucherReportRepository.summarizeIncome(EVENT)).thenReturn(income("3000000", "1500000"));
        lenient().when(financialVoucherReportRepository.findVouchersByEventId(EVENT)).thenReturn(List.of(
                // advance already settled by a Valid settlement
                projection("Advance", "ADV_1", "ADV_1", "2026-03-01T02:00:00Z", "MEM_RECIPIENT",
                        "Lê Văn Nhận", "2000000", "Valid", "Mua hương nến", null, null, null,
                        "2026-03-10T02:00:00Z"),
                // advance still open
                projection("Advance", "ADV_2", "ADV_2", "2026-03-02T02:00:00Z", "MEM_RECIPIENT",
                        "Lê Văn Nhận", "1000000", "PendingSettlement", "Thuê mâm cỗ", null, null, null,
                        "2026-12-31T02:00:00Z"),
                // cash contribution
                projection("Contribution", "CTB_1", "PT-001", "2026-03-03T02:00:00Z", "MEM_DONOR",
                        "Lê Thị Mai", "3000000", "Received", "Giỗ Tổ 2026", "Cash", null, null, null),
                // in-kind contribution still pending processing
                projection("Contribution", "CTB_2", "PT-002", "2026-03-04T02:00:00Z", "MEM_DONOR",
                        "Lê Thị Mai", "1500000", "Pending", "Giỗ Tổ 2026", null, "Mâm cỗ mặn", null, null),
                // settled settlement voucher
                projection("Settlement", "STL_1", "STL_1", "2026-03-05T02:00:00Z", "MEM_RECIPIENT",
                        "Lê Văn Nhận", "1800000", "Valid", "Mua hương nến", null, "Hoá đơn chợ",
                        "https://example.invalid/inv.pdf", "2026-03-10T02:00:00Z"),
                // pending settlement voucher
                projection("Settlement", "STL_2", "STL_2", "2026-03-06T02:00:00Z", "MEM_RECIPIENT",
                        "Lê Văn Nhận", "1200000", "PendingReview", "Thuê mâm cỗ", null, null, null,
                        "2026-12-31T02:00:00Z")));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Event event() {
        return Event.builder()
                .eventId(EVENT).clanId(CLAN).eventName("Giỗ Tổ 2026")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Từ đường").status(EventStatus.Ongoing)
                .createdBy("ACC_HEAD")
                .build();
    }

    private IncomeProjection income(String cash, String inKind) {
        BigDecimal cashAmount = new BigDecimal(cash);
        BigDecimal inKindAmount = new BigDecimal(inKind);
        return new IncomeProjection() {
            @Override
            public BigDecimal getCashIncome() {
                return cashAmount;
            }

            @Override
            public BigDecimal getInKindIncome() {
                return inKindAmount;
            }
        };
    }

    private FinancialVoucherProjection projection(String type, String id, String code, String issuedAt,
                                                  String personId, String personName, String amount, String status,
                                                  String reference, String paymentMethod, String notes,
                                                  String invoiceUrl, String deadline) {
        Instant issued = Instant.parse(issuedAt);
        BigDecimal value = new BigDecimal(amount);
        Instant deadlineInstant = deadline != null ? Instant.parse(deadline) : null;
        return new FinancialVoucherProjection() {
            @Override
            public String getVoucherType() {
                return type;
            }

            @Override
            public String getVoucherId() {
                return id;
            }

            @Override
            public String getVoucherCode() {
                return code;
            }

            @Override
            public Instant getIssuedAt() {
                return issued;
            }

            @Override
            public String getRelatedPersonId() {
                return personId;
            }

            @Override
            public String getRelatedPersonName() {
                return personName;
            }

            @Override
            public BigDecimal getAmount() {
                return value;
            }

            @Override
            public String getStatus() {
                return status;
            }

            @Override
            public String getReferenceLabel() {
                return reference;
            }

            @Override
            public String getPaymentMethod() {
                return paymentMethod;
            }

            @Override
            public String getNotes() {
                return notes;
            }

            @Override
            public String getInvoiceUrl() {
                return invoiceUrl;
            }

            @Override
            public Instant getSettlementDeadline() {
                return deadlineInstant;
            }
        };
    }

    private FinancialVoucherRow row(FinancialVouchersReportResponse response, String voucherId) {
        return response.vouchers().stream()
                .filter(r -> r.voucherId().equals(voucherId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("voucher " + voucherId + " missing"));
    }

    // ------------------------------------------------------------------ listing

    @Test
    @DisplayName("lists every voucher type of the event with the shared columns filled")
    void listsAllVoucherTypes() {
        FinancialVouchersReportResponse response = service.getFinancialVouchers(EVENT, null, 0, 50);

        assertThat(response.event().eventId()).isEqualTo(EVENT);
        assertThat(response.event().eventName()).isEqualTo("Giỗ Tổ 2026");
        assertThat(response.vouchers()).hasSize(6);
        assertThat(response.summary().advanceCount()).isEqualTo(2);
        assertThat(response.summary().contributionCount()).isEqualTo(2);
        assertThat(response.summary().settlementCount()).isEqualTo(2);
        assertThat(response.summary().voucherCount()).isEqualTo(6);

        FinancialVoucherRow contribution = row(response, "CTB_1");
        assertThat(contribution.voucherType()).isEqualTo("Contribution");
        assertThat(contribution.voucherCode()).isEqualTo("PT-001");
        assertThat(contribution.relatedPersonName()).isEqualTo("Lê Thị Mai");
        assertThat(contribution.amount()).isEqualByComparingTo("3000000");
        assertThat(contribution.paymentMethod()).isEqualTo("Cash");
        assertThat(contribution.settled()).isTrue();

        FinancialVoucherRow settlement = row(response, "STL_1");
        assertThat(settlement.invoiceUrl()).isEqualTo("https://example.invalid/inv.pdf");
        assertThat(settlement.settled()).isTrue();
    }

    @Test
    @DisplayName("an advance is settled only once a settlement voucher exists")
    void derivesAdvanceSettlementState() {
        FinancialVouchersReportResponse response = service.getFinancialVouchers(EVENT, null, 0, 50);

        assertThat(row(response, "ADV_1").settled()).isTrue();
        assertThat(row(response, "ADV_2").settled()).isFalse();
        assertThat(row(response, "ADV_2").status()).isEqualTo("PendingSettlement");
    }

    @Test
    @DisplayName("advances in NeedsExplanation, ChoDoiSoat, PendingReview, ChoGiaoTien, ChuaTatToan or QuaHan are not settled")
    void onlyFinalizedAdvancesAreSettled() {
        when(financialVoucherReportRepository.findVouchersByEventId(EVENT)).thenReturn(List.of(
                projection("Advance", "A1", "A1", "2026-03-01T02:00:00Z", "M", "P", "100", "NeedsExplanation", "T", null, null, null, null),
                projection("Advance", "A2", "A2", "2026-03-01T02:00:00Z", "M", "P", "100", "ChoDoiSoat", "T", null, null, null, null),
                projection("Advance", "A3", "A3", "2026-03-01T02:00:00Z", "M", "P", "100", "PendingReview", "T", null, null, null, null),
                projection("Advance", "A4", "A4", "2026-03-01T02:00:00Z", "M", "P", "100", "ChoGiaoTien", "T", null, null, null, null),
                projection("Advance", "A5", "A5", "2026-03-01T02:00:00Z", "M", "P", "100", "ChuaTatToan", "T", null, null, null, null),
                projection("Advance", "A6", "A6", "2026-03-01T02:00:00Z", "M", "P", "100", "QuaHan", "T", null, null, null, null),
                projection("Advance", "A7", "A7", "2026-03-01T02:00:00Z", "M", "P", "100", "DaTatToan", "T", null, null, null, null),
                projection("Advance", "A8", "A8", "2026-03-01T02:00:00Z", "M", "P", "100", "Valid", "T", null, null, null, null),
                projection("Advance", "A9", "A9", "2026-03-01T02:00:00Z", "M", "P", "100", "Settled", "T", null, null, null, null)));

        FinancialVouchersReportResponse response = service.getFinancialVouchers(EVENT, null, 0, 50);

        for (String open : List.of("A1", "A2", "A3", "A4", "A5", "A6")) {
            assertThat(row(response, open).settled()).as(open).isFalse();
        }
        for (String done : List.of("A7", "A8", "A9")) {
            assertThat(row(response, done).settled()).as(done).isTrue();
        }
    }

    @Test
    @DisplayName("export totals row counts the filtered vouchers, matching the summed amount")
    void exportTotalsRowUsesFilteredVoucherCount() {
        when(reportExporter.render(any(), eq("csv"))).thenReturn(
                new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.csv", "text/csv"));

        service.exportFinancialVouchers(EVENT, "Contribution", "csv");

        ArgumentCaptor<ReportDocument> captor = ArgumentCaptor.forClass(ReportDocument.class);
        verify(reportExporter).render(captor.capture(), eq("csv"));
        var totalsRow = captor.getValue().sections().get(1).totalsRow();
        assertThat(totalsRow.get(2).value()).isEqualTo("2 chứng từ");
        assertThat((BigDecimal) totalsRow.get(5).value()).isEqualByComparingTo("4500000");
    }

    @Test
    @DisplayName("in-kind contributions are settled when consumed/returned, not while pending")
    void derivesContributionSettlementState() {
        FinancialVouchersReportResponse response = service.getFinancialVouchers(EVENT, null, 0, 50);

        assertThat(row(response, "CTB_2").settled()).isFalse();
    }

    // ------------------------------------------------------------------ balance

    @Test
    @DisplayName("balance = income - settled expenses, with pending expenses reported separately")
    void computesBalance() {
        FinancialVouchersReportResponse response = service.getFinancialVouchers(EVENT, null, 0, 50);

        var summary = response.summary();
        assertThat(summary.cashIncome()).isEqualByComparingTo("3000000");
        assertThat(summary.inKindIncome()).isEqualByComparingTo("1500000");
        assertThat(summary.totalIncome()).isEqualByComparingTo("4500000");
        assertThat(summary.totalExpense()).isEqualByComparingTo("1800000");
        assertThat(summary.pendingExpense()).isEqualByComparingTo("1200000");
        assertThat(summary.balance()).isEqualByComparingTo("2700000");
        assertThat(summary.balanceStatus()).isEqualTo("SURPLUS");
        assertThat(summary.balanced()).isFalse();
    }

    @Test
    @DisplayName("a deficit and an exact balance are labelled correctly")
    void labelsDeficitAndBalanced() {
        when(financialVoucherReportRepository.summarizeIncome(EVENT)).thenReturn(income("100000", "0"));

        assertThat(service.getFinancialVouchers(EVENT, null, 0, 50).summary().balanceStatus()).isEqualTo("DEFICIT");

        when(financialVoucherReportRepository.summarizeIncome(EVENT)).thenReturn(income("1800000", "0"));
        FinancialVouchersReportResponse balanced = service.getFinancialVouchers(EVENT, null, 0, 50);
        assertThat(balanced.summary().balanceStatus()).isEqualTo("BALANCED");
        assertThat(balanced.summary().balanced()).isTrue();
    }

    @Test
    @DisplayName("byType aggregates count, amount and settled count per voucher type")
    void aggregatesByType() {
        var byType = service.getFinancialVouchers(EVENT, null, 0, 50).summary().byType();

        assertThat(byType).hasSize(3);
        assertThat(byType).extracting(com.familyfund.event.internal.dto.response
                        .FinancialVouchersReportSummary.TypeTotal::voucherType)
                .containsExactly("Advance", "Contribution", "Settlement");
        assertThat(byType.get(0).totalAmount()).isEqualByComparingTo("3000000");
        assertThat(byType.get(0).settledCount()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ filters and paging

    @Test
    @DisplayName("voucherType narrows the list but never the balance")
    void filtersByType() {
        FinancialVouchersReportResponse response = service.getFinancialVouchers(EVENT, "Contribution", 0, 50);

        assertThat(response.vouchers()).hasSize(2);
        assertThat(response.vouchers()).allSatisfy(r -> assertThat(r.voucherType()).isEqualTo("Contribution"));
        assertThat(response.filters().voucherType()).isEqualTo("Contribution");
        assertThat(response.summary().voucherCount()).isEqualTo(6);
        assertThat(response.summary().balance()).isEqualByComparingTo("2700000");
    }

    @Test
    @DisplayName("voucherType is case-insensitive and rejects unknown values with 400")
    void validatesVoucherType() {
        assertThat(service.getFinancialVouchers(EVENT, "settlement", 0, 50).vouchers()).hasSize(2);

        assertThatThrownBy(() -> service.getFinancialVouchers(EVENT, "Receipt", 0, 50))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Advance");
    }

    @Test
    @DisplayName("paging slices the list but reports the size of the whole filtered set")
    void paginates() {
        FinancialVouchersReportResponse first = service.getFinancialVouchers(EVENT, null, 0, 2);
        FinancialVouchersReportResponse third = service.getFinancialVouchers(EVENT, null, 2, 2);

        assertThat(first.vouchers()).hasSize(2);
        assertThat(first.page().totalElements()).isEqualTo(6);
        assertThat(first.page().totalPages()).isEqualTo(3);
        assertThat(third.vouchers()).hasSize(2);
        assertThat(third.page().page()).isEqualTo(2);
        assertThat(service.getFinancialVouchers(EVENT, null, 9, 2).vouchers()).isEmpty();
    }

    // ------------------------------------------------------------------ guard rails

    @Test
    @DisplayName("400: eventId is mandatory")
    void requiresEventId() {
        assertThatThrownBy(() -> service.getFinancialVouchers(" ", null, 0, 50))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("eventId");
        verify(financialVoucherReportRepository, never()).findVouchersByEventId(any());
    }

    @Test
    @DisplayName("404: an event outside the clan")
    void rejectsForeignEvent() {
        when(eventRepository.findByEventIdAndClanId("EVT_OTHER", CLAN)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getFinancialVouchers("EVT_OTHER", null, 0, 50))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(financialVoucherReportRepository, never()).findVouchersByEventId(eq("EVT_OTHER"));
    }

    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export renders the same voucher list as the JSON endpoint")
    void exportsReport() {
        when(reportExporter.render(any(), eq("xlsx"))).thenReturn(
                new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.xlsx", "application/x-xlsx"));

        var file = service.exportFinancialVouchers(EVENT, null, "xlsx");

        assertThat(file.filename()).isEqualTo("f.xlsx");
        ArgumentCaptor<ReportDocument> captor = ArgumentCaptor.forClass(ReportDocument.class);
        verify(reportExporter).render(captor.capture(), eq("xlsx"));
        ReportDocument document = captor.getValue();
        assertThat(document.fileBaseName()).isEqualTo("bang-ke-chung-tu-tai-chinh");
        assertThat(document.sections()).hasSize(2);
        assertThat(document.sections().get(1).rows()).hasSize(6);
    }

    // ------------------------------------------------------------------ US-70 RBAC matrix

    @Test
    @DisplayName("ROLE_BRANCH_HEAD only receives vouchers and totals within managed subtree")
    void branchHeadSeesOnlyManagedSubtreeVouchers() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)).thenReturn(true);
        when(eventSecurity.hasContextualReadRole(EVENT, EventRole.EventTreasurer, EventRole.HeadOfOrganizer))
                .thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_BH"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_BH"))
                .thenReturn(List.of("BR_DONOR", "BR_DONOR_SUB"));
        when(genealogyQueryService.findMemberSummaries(Set.of("MEM_RECIPIENT", "MEM_DONOR")))
                .thenReturn(Map.of(
                        "MEM_RECIPIENT", new MemberSummaryDto("MEM_RECIPIENT", "Lê Văn Nhận", CLAN, "BR_OTHER"),
                        "MEM_DONOR", new MemberSummaryDto("MEM_DONOR", "Lê Thị Mai", CLAN, "BR_DONOR_SUB")));

        FinancialVouchersReportResponse report = service.getFinancialVouchers(EVENT, null, 0, 50);

        assertThat(report.vouchers()).extracting(FinancialVoucherRow::voucherId)
                .containsExactly("CTB_1", "CTB_2");
        assertThat(report.summary().cashIncome()).isEqualByComparingTo("3000000.00");
        assertThat(report.summary().inKindIncome()).isEqualByComparingTo("1500000.00");
        assertThat(report.summary().totalExpense()).isEqualByComparingTo("0.00");
        verify(financialVoucherReportRepository, never()).summarizeIncome(any());
    }

    @Test
    @DisplayName("EventTreasurer / HeadOfOrganizer sees full event vouchers via contextual read role")
    void eventOrganizerSeesFullVouchers() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(eventSecurity.hasContextualReadRole(EVENT, EventRole.EventTreasurer, EventRole.HeadOfOrganizer))
                .thenReturn(true);

        FinancialVouchersReportResponse report = service.getFinancialVouchers(EVENT, null, 0, 50);

        assertThat(report.vouchers()).hasSize(6);
        assertThat(report.summary().totalIncome()).isEqualByComparingTo("4500000.00");
    }

    @Test
    @DisplayName("Plain ROLE_MEMBER without contextual role is denied")
    void plainMemberIsDenied() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)).thenReturn(false);
        when(eventSecurity.hasContextualReadRole(EVENT, EventRole.EventTreasurer, EventRole.HeadOfOrganizer))
                .thenReturn(false);

        assertThatThrownBy(() -> service.getFinancialVouchers(EVENT, null, 0, 50))
                .isInstanceOf(AccessDeniedException.class);
    }
}