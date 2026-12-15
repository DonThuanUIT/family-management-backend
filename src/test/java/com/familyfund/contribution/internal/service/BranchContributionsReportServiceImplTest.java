package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.internal.dto.response.BranchContributionReportRow;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportResponse;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository.BranchDirectContributionProjection;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.BranchHierarchyNodeDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests of {@link BranchContributionsReportServiceImpl} (US-69): the roll-up arithmetic over a three-level branch
 * tree, ranking/share, the filters, and who may see which branches.
 *
 * <p>The roll-up is the risky part — if it drifts from {@code tinhTongDongGopDeQuy} (US-11) the two APIs tell different
 * stories about the same clan — so the assertions are on exact amounts, not on "no exception".</p>
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class BranchContributionsReportServiceImplTest {

    private static final String CLAN = "CLAN_69";
    private static final String EVENT = "EVT_GIO_2026";

    @Mock
    private ContributionMemberDetailRepository contributionMemberDetailRepository;
    @Mock
    private GenealogyQueryService genealogyQueryService;
    @Mock
    private EventQueryService eventQueryService;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private com.familyfund.core.export.TabularReportExporter reportExporter;

    @InjectMocks
    private BranchContributionsReportServiceImpl service;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN);
        // Default caller: clan head, so the whole tree is visible unless a test says otherwise.
        lenient().when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        lenient().when(genealogyQueryService.findBranchForest(CLAN)).thenReturn(forest());
        lenient().when(contributionMemberDetailRepository.aggregateDirectContributionsByClan(anyString(), any(), any()))
                .thenReturn(List.of(
                        projection("BR_ROOT", "600000", "400000", 2, 2),
                        projection("BR_A", "2000000", "0", 1, 1),
                        projection("BR_A1", "0", "3000000", 1, 1)));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    // tree: BR_ROOT ─┬ BR_A ── BR_A1
    //                └ BR_B  (no contributions)
    private List<BranchHierarchyNodeDto> forest() {
        BranchHierarchyNodeDto a1 = node("BR_A1", "Chi Hai - Nhánh 1", "BR_A", 3, List.of());
        BranchHierarchyNodeDto a = node("BR_A", "Chi Hai", "BR_ROOT", 2, List.of(a1));
        BranchHierarchyNodeDto b = node("BR_B", "Chi Ba", "BR_ROOT", 2, List.of());
        BranchHierarchyNodeDto root = node("BR_ROOT", "Chi Trưởng", null, 1, List.of(a, b));
        return List.of(root);
    }

    private BranchHierarchyNodeDto node(String id, String name, String parentId, int generation,
                                        List<BranchHierarchyNodeDto> children) {
        return new BranchHierarchyNodeDto(id, CLAN, name, generation, parentId, null, null, null, 3, children);
    }

    private BranchDirectContributionProjection projection(String branchId, String cash, String inKind,
                                                          int contributingMembers, int contributions) {
        BigDecimal cashAmount = new BigDecimal(cash);
        BigDecimal inKindAmount = new BigDecimal(inKind);
        return new BranchDirectContributionProjection() {
            @Override
            public String getBranchId() {
                return branchId;
            }

            @Override
            public BigDecimal getDirectTotalAmount() {
                return cashAmount.add(inKindAmount);
            }

            @Override
            public BigDecimal getDirectCashAmount() {
                return cashAmount;
            }

            @Override
            public BigDecimal getDirectInKindAmount() {
                return inKindAmount;
            }

            @Override
            public Integer getContributingMemberCount() {
                return contributingMembers;
            }

            @Override
            public Integer getContributionCount() {
                return contributions;
            }
        };
    }

    private BranchContributionReportRow row(BranchContributionsReportResponse response, String branchId) {
        return response.branches().stream()
                .filter(r -> r.branchId().equals(branchId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("branch " + branchId + " missing from the report"));
    }

    // ------------------------------------------------------------------ roll-up

    @Test
    @DisplayName("each branch reports its own donations plus every branch below it")
    void rollsUpDescendantBranches() {
        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(response.branches()).hasSize(4);
        // BR_A1: 3,000,000 in-kind, nothing below it
        assertThat(row(response, "BR_A1").recursiveTotalAmount()).isEqualByComparingTo("3000000");
        assertThat(row(response, "BR_A1").descendantsTotalAmount()).isEqualByComparingTo("0");
        // BR_A: 2,000,000 cash + 3,000,000 from BR_A1
        assertThat(row(response, "BR_A").directTotalAmount()).isEqualByComparingTo("2000000");
        assertThat(row(response, "BR_A").descendantsTotalAmount()).isEqualByComparingTo("3000000");
        assertThat(row(response, "BR_A").recursiveTotalAmount()).isEqualByComparingTo("5000000");
        // BR_ROOT: 1,000,000 own + 5,000,000 from BR_A
        assertThat(row(response, "BR_ROOT").directTotalAmount()).isEqualByComparingTo("1000000");
        assertThat(row(response, "BR_ROOT").recursiveCashAmount()).isEqualByComparingTo("2600000");
        assertThat(row(response, "BR_ROOT").recursiveInKindAmount()).isEqualByComparingTo("3400000");
        assertThat(row(response, "BR_ROOT").recursiveTotalAmount()).isEqualByComparingTo("6000000");
        // the clan total equals the root's rolled-up total (no double counting)
        assertThat(response.summary().clanTotalAmount()).isEqualByComparingTo("6000000");
        assertThat(response.summary().clanCashAmount()).isEqualByComparingTo("2600000");
        assertThat(response.summary().clanInKindAmount()).isEqualByComparingTo("3400000");
    }

    @Test
    @DisplayName("a branch without donations is still listed, with zeros")
    void listsBranchWithoutContributions() {
        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        BranchContributionReportRow b = row(response, "BR_B");
        assertThat(b.directTotalAmount()).isEqualByComparingTo("0");
        assertThat(b.recursiveTotalAmount()).isEqualByComparingTo("0");
        assertThat(b.sharePercent()).isEqualByComparingTo("0");
        assertThat(b.leaf()).isTrue();
        assertThat(response.summary().branchCount()).isEqualTo(4);
        assertThat(response.summary().contributingBranchCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("branches are ranked by rolled-up total, with share of the clan total")
    void ranksAndComputesShare() {
        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(response.branches()).extracting(BranchContributionReportRow::branchId)
                .containsExactly("BR_ROOT", "BR_A", "BR_A1", "BR_B");
        assertThat(response.branches()).extracting(BranchContributionReportRow::rank)
                .containsExactly(1, 2, 3, 4);
        assertThat(row(response, "BR_ROOT").sharePercent()).isEqualByComparingTo("100.00");
        assertThat(row(response, "BR_A").sharePercent()).isEqualByComparingTo("83.33");
        assertThat(row(response, "BR_A1").sharePercent()).isEqualByComparingTo("50.00");
        assertThat(response.summary().topBranchId()).isEqualTo("BR_ROOT");
        assertThat(response.summary().topBranchAmount()).isEqualByComparingTo("6000000");
        assertThat(response.summary().averagePerBranch()).isEqualByComparingTo("1500000");
    }

    @Test
    @DisplayName("equal totals share the same rank (dense ranking)")
    void tiesShareRank() {
        when(contributionMemberDetailRepository.aggregateDirectContributionsByClan(anyString(), any(), any()))
                .thenReturn(List.of(
                        projection("BR_A", "1000000", "0", 1, 1),
                        projection("BR_B", "1000000", "0", 1, 1)));

        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(row(response, "BR_A").rank()).isEqualTo(row(response, "BR_B").rank());
        assertThat(row(response, "BR_A").rank()).isEqualTo(2); // BR_ROOT (1,000,000 roll-up) is first on name order
    }

    @Test
    @DisplayName("depth and parent links let the client rebuild the tree from the flat list")
    void exposesHierarchyFields() {
        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(row(response, "BR_ROOT").depth()).isZero();
        assertThat(row(response, "BR_A").depth()).isEqualTo(1);
        assertThat(row(response, "BR_A1").depth()).isEqualTo(2);
        assertThat(row(response, "BR_A1").parentBranchId()).isEqualTo("BR_A");
        assertThat(row(response, "BR_A").childBranchCount()).isEqualTo(1);
        assertThat(row(response, "BR_ROOT").leaf()).isFalse();
        assertThat(row(response, "BR_ROOT").generationLevel()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ filters

    @Test
    @DisplayName("eventId is validated against the clan and echoed with its name")
    void filtersByEvent() {
        when(eventQueryService.findEventSummary(EVENT))
                .thenReturn(Optional.of(new EventSummaryDto(EVENT, CLAN, "Giỗ Tổ 2026", null, null)));

        BranchContributionsReportResponse response = service.getBranchContributions(EVENT, null, null);

        assertThat(response.filters().eventId()).isEqualTo(EVENT);
        assertThat(response.filters().eventName()).isEqualTo("Giỗ Tổ 2026");
        verify(contributionMemberDetailRepository).aggregateDirectContributionsByClan(CLAN, EVENT, null);
    }

    @Test
    @DisplayName("404: an unknown event")
    void rejectsUnknownEvent() {
        when(eventQueryService.findEventSummary("EVT_NOPE")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getBranchContributions("EVT_NOPE", null, null))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(contributionMemberDetailRepository, never())
                .aggregateDirectContributionsByClan(anyString(), any(), any());
    }

    @Test
    @DisplayName("404: an event of another clan never leaks into the report")
    void rejectsForeignEvent() {
        when(eventQueryService.findEventSummary("EVT_FOREIGN"))
                .thenReturn(Optional.of(new EventSummaryDto("EVT_FOREIGN", "CLAN_OTHER", "Sự kiện khác", null, null)));

        assertThatThrownBy(() -> service.getBranchContributions("EVT_FOREIGN", null, null))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("year is passed to the aggregation and out-of-range years answer 400")
    void validatesYear() {
        service.getBranchContributions(null, 2026, null);
        verify(contributionMemberDetailRepository).aggregateDirectContributionsByClan(CLAN, null, 2026);

        assertThatThrownBy(() -> service.getBranchContributions(null, 1800, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("1900");
        assertThatThrownBy(() -> service.getBranchContributions(null, 3000, null))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("branchId limits the report to that subtree, so shares are of the scoped total")
    void scopesToBranchSubtree() {
        BranchContributionsReportResponse response = service.getBranchContributions(null, null, "BR_A");

        assertThat(response.branches()).extracting(BranchContributionReportRow::branchId)
                .containsExactly("BR_A", "BR_A1");
        assertThat(response.filters().branchId()).isEqualTo("BR_A");
        assertThat(response.summary().clanTotalAmount()).isEqualByComparingTo("5000000");
        assertThat(row(response, "BR_A").sharePercent()).isEqualByComparingTo("100.00");
        assertThat(row(response, "BR_A1").sharePercent()).isEqualByComparingTo("60.00");
    }

    @Test
    @DisplayName("404: an unknown branch id")
    void rejectsUnknownBranch() {
        assertThatThrownBy(() -> service.getBranchContributions(null, null, "BR_MISSING"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export: renders the same report the JSON endpoint returns (no second aggregation)")
    void exportsTheSameReport() {
        when(reportExporter.render(any(), any())).thenReturn(
                new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.xlsx", "application/x-xlsx"));

        var file = service.exportBranchContributions(null, null, null, "xlsx");

        assertThat(file.filename()).isEqualTo("f.xlsx");
        var captor = org.mockito.ArgumentCaptor.forClass(com.familyfund.core.export.ReportDocument.class);
        verify(reportExporter).render(captor.capture(), eq("xlsx"));
        var document = captor.getValue();
        assertThat(document.fileBaseName()).isEqualTo("bao-cao-dong-gop-theo-nhanh");
        assertThat(document.title()).contains("SO SÁNH GIỮA CÁC CHI HỌ");
        assertThat(document.sections()).hasSize(1);
        var section = document.sections().getFirst();
        assertThat(section.columns()).hasSize(11);
        assertThat(section.rows()).hasSize(4);
        // totals row carries the clan total (6,000,000), non-double-counted descendants (5,000,000), and full share (100.00)
        assertThat((BigDecimal) section.totalsRow().get(3).value()).isEqualByComparingTo("6000000");
        assertThat((BigDecimal) section.totalsRow().get(4).value()).isEqualByComparingTo("5000000");
        assertThat((BigDecimal) section.totalsRow().get(5).value()).isEqualByComparingTo("6000000");
        assertThat((BigDecimal) section.totalsRow().get(9).value()).isEqualByComparingTo("100.00");
        assertThat(document.metaLines()).anySatisfy(line -> assertThat(line).contains("Phạm vi: toàn dòng họ"));
    }

    @Test
    @DisplayName("export: the branch-head scope is carried into the file header")
    void exportReflectsScope() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_A_HEAD"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_A_HEAD")).thenReturn(List.of("BR_A"));
        when(genealogyQueryService.findMemberSummary("MEM_A_HEAD")).thenReturn(Optional.empty());
        when(reportExporter.render(any(), any())).thenReturn(
                new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.pdf", "application/pdf"));

        service.exportBranchContributions(null, null, null, "pdf");

        var captor = org.mockito.ArgumentCaptor.forClass(com.familyfund.core.export.ReportDocument.class);
        verify(reportExporter).render(captor.capture(), eq("pdf"));
        assertThat(captor.getValue().metaLines())
                .anySatisfy(line -> assertThat(line).contains("các chi bạn quản lý"));
        assertThat(captor.getValue().sections().getFirst().rows()).hasSize(2);
    }

    // ------------------------------------------------------------------ authorization

    @Test
    @DisplayName("a branch head only sees their own branch and its descendants")
    void branchHeadSeesOwnSubtreeOnly() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_A_HEAD"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_A_HEAD")).thenReturn(List.of("BR_A"));
        when(genealogyQueryService.findMemberSummary("MEM_A_HEAD"))
                .thenReturn(Optional.of(new MemberSummaryDto("MEM_A_HEAD", "Trưởng Chi Hai", CLAN, "BR_A")));

        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(response.branches()).extracting(BranchContributionReportRow::branchId)
                .containsExactly("BR_A", "BR_A1");
        assertThat(response.filters().scopedToOwner()).isTrue();
        assertThat(response.summary().clanTotalAmount()).isEqualByComparingTo("5000000");
        assertThat(row(response, "BR_A").sharePercent()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("403: a branch head cannot request another branch's numbers")
    void branchHeadCannotReportForeignBranch() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_A_HEAD"));
        when(genealogyQueryService.getBranchIdsManagedByMember(CLAN, "MEM_A_HEAD")).thenReturn(List.of("BR_A"));
        when(genealogyQueryService.findMemberSummary("MEM_A_HEAD")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getBranchContributions(null, null, "BR_B"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("403: an account without a member profile cannot read the branch report")
    void callerWithoutMemberProfileIsDenied() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getBranchContributions(null, null, null))
                .isInstanceOf(AccessDeniedException.class);
        verify(contributionMemberDetailRepository, never())
                .aggregateDirectContributionsByClan(anyString(), any(), any());
    }

    // ------------------------------------------------------------------ edge cases

    @Test
    @DisplayName("a clan without branches answers an empty report, not nulls")
    void handlesClanWithoutBranches() {
        when(genealogyQueryService.findBranchForest(CLAN)).thenReturn(List.of());

        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(response.branches()).isEmpty();
        assertThat(response.summary().branchCount()).isZero();
        assertThat(response.summary().clanTotalAmount()).isEqualByComparingTo("0");
        assertThat(response.summary().topBranchId()).isNull();
    }

    @Test
    @DisplayName("a zero clan total does not divide by zero when computing shares")
    void handlesZeroClanTotal() {
        when(contributionMemberDetailRepository.aggregateDirectContributionsByClan(anyString(), any(), any()))
                .thenReturn(List.of());

        BranchContributionsReportResponse response = service.getBranchContributions(null, null, null);

        assertThat(response.branches()).hasSize(4);
        assertThat(response.branches()).allSatisfy(r ->
                assertThat(r.sharePercent()).isEqualByComparingTo("0"));
        assertThat(response.summary().averagePerBranch()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("blank filters are treated as absent")
    void treatsBlankFiltersAsAbsent() {
        BranchContributionsReportResponse response = service.getBranchContributions("  ", null, "   ");

        assertThat(response.filters().eventId()).isNull();
        assertThat(response.filters().branchId()).isNull();
        verify(contributionMemberDetailRepository).aggregateDirectContributionsByClan(eq(CLAN), isNull(), isNull());
    }
}
