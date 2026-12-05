package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.internal.dto.response.BranchContributionReportRow;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportSummary;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Báo cáo đóng góp theo nhánh (US-69).
 *
 * <p>Với mỗi chi họ trong dòng họ, báo cáo tính <b>tổng đóng góp của nhánh và toàn bộ nhánh con</b> — đúng phép cộng dồn
 * mà {@code tinhTongDongGopDeQuy} (US-11) thực hiện — rồi so sánh các chi với nhau bằng thứ hạng và tỷ trọng.</p>
 *
 * <p>Hai nguồn dữ liệu, cả hai đều qua {@code api} của module sở hữu (không join bảng nội bộ):</p>
 * <ol>
 *   <li>{@code genealogy::api#findBranchForest} — cây nhánh của dòng họ (tên, cha, đời, số thành viên).</li>
 *   <li>{@code contribution_member_details} gom theo nhánh, một truy vấn cho cả dòng họ thay vì N lần CTE đệ quy.</li>
 * </ol>
 *
 * <p>Phần cộng dồn làm trong bộ nhớ theo thứ tự hậu duyệt trên cây nhánh: mỗi nhánh = đóng góp trực tiếp + tổng các nhánh
 * con, với tập {@code visited} để cây dữ liệu lỗi (chu trình) không gây treo.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BranchContributionsReportServiceImpl implements BranchContributionsReportService {

    private static final int MIN_YEAR = 1900;
    private static final int MAX_YEAR = 2100;

    private final ContributionMemberDetailRepository contributionMemberDetailRepository;
    private final GenealogyQueryService genealogyQueryService;
    private final EventQueryService eventQueryService;
    private final CurrentUserProvider currentUserProvider;

    @Override
    public BranchContributionsReportResponse getBranchContributions(String eventId, Integer year, String branchId) {
        String clanId = TenantContext.getClanId();
        EventSummaryDto event = resolveEvent(clanId, eventId);
        Integer normalizedYear = validateYear(year);
        String normalizedBranchId = normalize(branchId);

        List<BranchHierarchyNodeDto> forest = genealogyQueryService.findBranchForest(clanId);
        Map<String, FlatBranch> flat = flatten(forest);

        if (normalizedBranchId != null && !flat.containsKey(normalizedBranchId)) {
            throw new ResourceNotFoundException("Branch not found with ID: " + normalizedBranchId);
        }

        Set<String> visible = resolveVisibleBranchIds(clanId, flat);
        if (normalizedBranchId != null && visible != null && !visible.contains(normalizedBranchId)) {
            throw new AccessDeniedException("Chi này không thuộc phạm vi quản lý của bạn");
        }

        List<String> scopeRoots = resolveScopeRoots(flat, normalizedBranchId, visible);
        Set<String> scope = collectScope(flat, scopeRoots, visible);
        if (scope.isEmpty()) {
            return emptyReport(event, normalizedYear, normalizedBranchId, visible != null);
        }

        Map<String, DirectStats> directByBranch = loadDirectStats(clanId, event, normalizedYear);

        Aggregation aggregation = aggregate(flat, scopeRoots, scope, directByBranch);

        return new BranchContributionsReportResponse(
                Instant.now(),
                new BranchContributionsReportResponse.ReportFilters(
                        event != null ? event.eventId() : null,
                        event != null ? event.eventName() : null,
                        normalizedYear,
                        normalizedBranchId,
                        visible != null),
                aggregation.summary(),
                aggregation.rows());
    }

    // ------------------------------------------------------------------ aggregation

    /**
     * Post-order walk over the visible part of the branch tree: each node's recursive total is
     * {@code direct + sum(children recursive)}, the same addition {@code tinhTongDongGopDeQuy} performs in US-11.
     */
    private Aggregation aggregate(Map<String, FlatBranch> flat,
                                  List<String> scopeRoots,
                                  Set<String> scope,
                                  Map<String, DirectStats> directByBranch) {
        List<BranchContributionReportRow> unsorted = new ArrayList<>();
        Totals clan = new Totals();
        Set<String> visited = new HashSet<>();

        for (String rootId : scopeRoots) {
            BranchTotals totals = walk(rootId, flat, scope, directByBranch, visited, 0, unsorted);
            clan.add(totals);
        }

        // Rank by rolled-up total, biggest first; equal amounts share a rank (dense ranking).
        List<BranchContributionReportRow> ranked = unsorted.stream()
                .sorted(Comparator.comparing(BranchContributionReportRow::recursiveTotalAmount).reversed()
                        .thenComparing(BranchContributionReportRow::branchName,
                                Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();

        List<BranchContributionReportRow> rows = new ArrayList<>(ranked.size());
        BigDecimal previous = null;
        int rank = 0;
        for (int i = 0; i < ranked.size(); i++) {
            BranchContributionReportRow row = ranked.get(i);
            if (previous == null || row.recursiveTotalAmount().compareTo(previous) != 0) {
                rank = i + 1;
                previous = row.recursiveTotalAmount();
            }
            rows.add(withShareAndRank(row, clan.total, rank));
        }

        BigDecimal average = rows.isEmpty()
                ? BigDecimal.ZERO
                : clan.total.divide(BigDecimal.valueOf(rows.size()), 2, RoundingMode.HALF_UP);
        BranchContributionReportRow top = rows.isEmpty() ? null : rows.getFirst();

        BranchContributionsReportSummary summary = new BranchContributionsReportSummary(
                rows.size(),
                (int) rows.stream().filter(r -> r.recursiveTotalAmount().signum() > 0).count(),
                clan.cash,
                clan.inKind,
                clan.total,
                average,
                top != null ? top.branchId() : null,
                top != null ? top.branchName() : null,
                top != null ? top.recursiveTotalAmount() : BigDecimal.ZERO);

        log.debug("Branch contributions report: {} branches, clan total {}", rows.size(), clan.total);
        return new Aggregation(summary, rows);
    }

    /** Recursive descent; returns the branch's own rolled-up totals and appends its row (pre-order). */
    private BranchTotals walk(String branchId,
                              Map<String, FlatBranch> flat,
                              Set<String> scope,
                              Map<String, DirectStats> directByBranch,
                              Set<String> visited,
                              int depth,
                              List<BranchContributionReportRow> out) {
        FlatBranch branch = flat.get(branchId);
        if (branch == null || !visited.add(branchId)) {
            return new BranchTotals();
        }
        DirectStats direct = directByBranch.getOrDefault(branchId, DirectStats.ZERO);

        List<String> childrenInScope = branch.children().stream().filter(scope::contains).toList();
        BranchTotals descendants = new BranchTotals();
        for (String childId : childrenInScope) {
            descendants = descendants.plus(walk(childId, flat, scope, directByBranch, visited, depth + 1, out));
        }

        BranchTotals self = new BranchTotals(
                direct.cash(),
                direct.inKind(),
                direct.contributingMemberCount(),
                direct.contributionCount());
        BranchTotals recursive = self.plus(descendants);

        out.add(new BranchContributionReportRow(
                branch.branchId(),
                branch.branchName(),
                branch.parentBranchId(),
                branch.generationLevel(),
                depth,
                childrenInScope.isEmpty(),
                branch.children().size(),
                branch.directMemberCount(),
                direct.contributingMemberCount(),
                direct.contributionCount(),
                direct.cash(),
                direct.inKind(),
                self.total,
                descendants.cash,
                descendants.inKind,
                descendants.total,
                recursive.cash,
                recursive.inKind,
                recursive.total,
                BigDecimal.ZERO,
                0));
        return recursive;
    }

    private BranchContributionReportRow withShareAndRank(BranchContributionReportRow row, BigDecimal clanTotal, int rank) {
        BigDecimal share = (clanTotal == null || clanTotal.signum() == 0)
                ? BigDecimal.ZERO
                : row.recursiveTotalAmount()
                        .multiply(BigDecimal.valueOf(100))
                        .divide(clanTotal, 2, RoundingMode.HALF_UP);
        return new BranchContributionReportRow(
                row.branchId(), row.branchName(), row.parentBranchId(), row.generationLevel(), row.depth(),
                row.leaf(), row.childBranchCount(), row.directMemberCount(), row.directContributingMemberCount(),
                row.directContributionCount(), row.directCashAmount(), row.directInKindAmount(), row.directTotalAmount(),
                row.descendantsCashAmount(), row.descendantsInKindAmount(), row.descendantsTotalAmount(),
                row.recursiveCashAmount(), row.recursiveInKindAmount(), row.recursiveTotalAmount(), share, rank);
    }

    // ------------------------------------------------------------------ data access

    private Map<String, DirectStats> loadDirectStats(String clanId, EventSummaryDto event, Integer year) {
        List<BranchDirectContributionProjection> projections =
                contributionMemberDetailRepository.aggregateDirectContributionsByClan(
                        clanId,
                        event != null ? event.eventId() : null,
                        year);
        Map<String, DirectStats> stats = new LinkedHashMap<>();
        if (projections == null) {
            return stats;
        }
        for (BranchDirectContributionProjection projection : projections) {
            if (projection.getBranchId() == null) {
                continue;
            }
            stats.put(projection.getBranchId(), new DirectStats(
                    amount(projection.getDirectCashAmount()),
                    amount(projection.getDirectInKindAmount()),
                    count(projection.getContributingMemberCount()),
                    count(projection.getContributionCount())));
        }
        return stats;
    }

    // ------------------------------------------------------------------ branch tree

    private Map<String, FlatBranch> flatten(List<BranchHierarchyNodeDto> forest) {
        Map<String, FlatBranch> flat = new LinkedHashMap<>();
        if (forest == null) {
            return flat;
        }
        Set<String> visited = new HashSet<>();
        for (BranchHierarchyNodeDto root : forest) {
            flattenNode(root, null, flat, visited);
        }
        return flat;
    }

    private void flattenNode(BranchHierarchyNodeDto node, String parentId, Map<String, FlatBranch> flat, Set<String> visited) {
        if (node == null || node.branchId() == null || !visited.add(node.branchId())) {
            return;
        }
        List<BranchHierarchyNodeDto> children = node.childBranches() != null ? node.childBranches() : List.of();
        List<String> childIds = children.stream()
                .filter(child -> child != null && child.branchId() != null)
                .map(BranchHierarchyNodeDto::branchId)
                .toList();
        flat.put(node.branchId(), new FlatBranch(
                node.branchId(),
                node.branchName(),
                parentId != null ? parentId : node.parentBranchId(),
                node.generationLevel(),
                node.directMemberCount(),
                childIds));
        for (BranchHierarchyNodeDto child : children) {
            flattenNode(child, node.branchId(), flat, visited);
        }
    }

    private List<String> resolveScopeRoots(Map<String, FlatBranch> flat, String branchId, Set<String> visible) {
        if (branchId != null) {
            return List.of(branchId);
        }
        List<String> roots = new ArrayList<>();
        for (FlatBranch branch : flat.values()) {
            boolean isRoot = branch.parentBranchId() == null
                    || !flat.containsKey(branch.parentBranchId())
                    || branch.parentBranchId().equals(branch.branchId());
            if (isRoot && (visible == null || visible.contains(branch.branchId()))) {
                roots.add(branch.branchId());
            }
        }
        // A branch head can manage a branch that is not a tree root: her visible set may have no root at all.
        if (roots.isEmpty() && visible != null) {
            for (String candidate : visible) {
                String parentId = flat.get(candidate) != null ? flat.get(candidate).parentBranchId() : null;
                if (parentId == null || !visible.contains(parentId)) {
                    roots.add(candidate);
                }
            }
        }
        return roots;
    }

    private Set<String> collectScope(Map<String, FlatBranch> flat, List<String> roots, Set<String> visible) {
        Set<String> scope = new LinkedHashSet<>();
        for (String root : roots) {
            collectSubtree(flat, root, visible, scope, new HashSet<>());
        }
        return scope;
    }

    private void collectSubtree(Map<String, FlatBranch> flat,
                                String branchId,
                                Set<String> visible,
                                Set<String> scope,
                                Set<String> guard) {
        FlatBranch branch = flat.get(branchId);
        if (branch == null || !guard.add(branchId) || (visible != null && !visible.contains(branchId))) {
            return;
        }
        scope.add(branchId);
        for (String childId : branch.children()) {
            collectSubtree(flat, childId, visible, scope, guard);
        }
    }

    /**
     * @return {@code null} when the caller may see the whole clan (CLAN_HEAD / ADMIN), otherwise the ids of the branches
     *         they may report on (a branch head: their branches and everything below them).
     */
    private Set<String> resolveVisibleBranchIds(String clanId, Map<String, FlatBranch> flat) {
        if (currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)
                || currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            return null;
        }
        String callerMemberId = currentUserProvider.currentMemberId()
                .orElseThrow(() -> new AccessDeniedException(
                        "Tài khoản chưa liên kết hồ sơ thành viên, không xem được báo cáo theo chi"));

        Set<String> roots = new LinkedHashSet<>();
        List<String> managed = genealogyQueryService.getBranchIdsManagedByMember(clanId, callerMemberId);
        if (managed != null) {
            managed.stream().filter(id -> id != null && !id.isBlank()).forEach(roots::add);
        }
        genealogyQueryService.findMemberSummary(callerMemberId)
                .map(MemberSummaryDto::branchId)
                .filter(id -> id != null && !id.isBlank())
                .ifPresent(roots::add);

        Set<String> visible = new LinkedHashSet<>();
        for (String root : roots) {
            collectSubtree(flat, root, null, visible, new HashSet<>());
        }
        return visible;
    }

    // ------------------------------------------------------------------ helpers

    private EventSummaryDto resolveEvent(String clanId, String eventId) {
        String normalized = normalize(eventId);
        if (normalized == null) {
            return null;
        }
        EventSummaryDto event = eventQueryService.findEventSummary(normalized)
                .orElseThrow(() -> new ResourceNotFoundException("Event not found with ID: " + normalized));
        if (event.clanId() != null && !event.clanId().equals(clanId)) {
            throw new ResourceNotFoundException("Event not found with ID: " + normalized);
        }
        return event;
    }

    private Integer validateYear(Integer year) {
        if (year == null) {
            return null;
        }
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new BadRequestException(
                    "Tham số 'year' phải nằm trong khoảng " + MIN_YEAR + ".." + MAX_YEAR + ", nhận được: " + year);
        }
        return year;
    }

    private BranchContributionsReportResponse emptyReport(EventSummaryDto event,
                                                          Integer year,
                                                          String branchId,
                                                          boolean scoped) {
        return new BranchContributionsReportResponse(
                Instant.now(),
                new BranchContributionsReportResponse.ReportFilters(
                        event != null ? event.eventId() : null,
                        event != null ? event.eventName() : null,
                        year,
                        branchId,
                        scoped),
                new BranchContributionsReportSummary(0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        BigDecimal.ZERO, null, null, BigDecimal.ZERO),
                List.of());
    }

    private static String normalize(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static BigDecimal amount(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static int count(Integer value) {
        return value != null ? value : 0;
    }

    // ------------------------------------------------------------------ value types

    private record FlatBranch(
            String branchId,
            String branchName,
            String parentBranchId,
            Integer generationLevel,
            int directMemberCount,
            List<String> children
    ) {}

    private record DirectStats(BigDecimal cash, BigDecimal inKind, int contributingMemberCount, int contributionCount) {
        static final DirectStats ZERO = new DirectStats(BigDecimal.ZERO, BigDecimal.ZERO, 0, 0);
    }

    private static final class BranchTotals {
        final BigDecimal cash;
        final BigDecimal inKind;
        final BigDecimal total;
        final int contributingMemberCount;
        final int contributionCount;

        BranchTotals() {
            this(BigDecimal.ZERO, BigDecimal.ZERO, 0, 0);
        }

        BranchTotals(BigDecimal cash, BigDecimal inKind, int contributingMemberCount, int contributionCount) {
            this.cash = cash;
            this.inKind = inKind;
            this.total = cash.add(inKind);
            this.contributingMemberCount = contributingMemberCount;
            this.contributionCount = contributionCount;
        }

        BranchTotals plus(BranchTotals other) {
            return new BranchTotals(
                    cash.add(other.cash),
                    inKind.add(other.inKind),
                    contributingMemberCount + other.contributingMemberCount,
                    contributionCount + other.contributionCount);
        }

    }

    /** Mutable accumulator for the clan total. */
    private static final class Totals {
        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal inKind = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;

        void add(BranchTotals branch) {
            cash = cash.add(branch.cash);
            inKind = inKind.add(branch.inKind);
            total = total.add(branch.total);
        }
    }

    private record Aggregation(BranchContributionsReportSummary summary, List<BranchContributionReportRow> rows) {}
}
