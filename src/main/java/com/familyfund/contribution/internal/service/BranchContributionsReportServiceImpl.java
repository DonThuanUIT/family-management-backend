package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.internal.dto.response.BranchContributionReportRow;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportSummary;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository.BranchDirectContributionProjection;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.export.CellKind;
import com.familyfund.core.export.ExportFile;
import com.familyfund.core.export.ReportCell;
import com.familyfund.core.export.ReportColumn;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.ReportSection;
import com.familyfund.core.export.TabularReportExporter;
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
    private static final java.time.format.DateTimeFormatter DATE_TIME_FMT =
            java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                    .withZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final int MAX_YEAR = 2100;

    private final ContributionMemberDetailRepository contributionMemberDetailRepository;
    private final GenealogyQueryService genealogyQueryService;
    private final EventQueryService eventQueryService;
    private final CurrentUserProvider currentUserProvider;
    private final TabularReportExporter reportExporter;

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

    @Override
    public ExportFile exportBranchContributions(String eventId, Integer year, String branchId, String format) {
        // The file is rendered from the same response the JSON endpoint returns, so the two can never disagree.
        BranchContributionsReportResponse report = getBranchContributions(eventId, year, branchId);
        return reportExporter.render(toDocument(report), format);
    }

    private ReportDocument toDocument(BranchContributionsReportResponse report) {
        List<ReportColumn> columns = List.of(
                new ReportColumn("STT", 4f, CellKind.NUMBER),
                new ReportColumn("Chi / Nhánh", 18f, CellKind.TEXT),
                new ReportColumn("Nhánh cha", 12f, CellKind.TEXT),
                new ReportColumn("Trực tiếp", 12f, CellKind.MONEY),
                new ReportColumn("Từ nhánh con", 13f, CellKind.MONEY),
                new ReportColumn("Tổng đệ quy", 13f, CellKind.MONEY),
                new ReportColumn("Tiền mặt", 12f, CellKind.MONEY),
                new ReportColumn("Hiện vật quy đổi", 13f, CellKind.MONEY),
                new ReportColumn("Thành viên ĐG", 10f, CellKind.NUMBER),
                new ReportColumn("Tỷ trọng (%)", 10f, CellKind.PERCENT),
                new ReportColumn("Hạng", 6f, CellKind.NUMBER));

        List<List<ReportCell>> rows = new ArrayList<>();
        int index = 1;
        for (BranchContributionReportRow row : report.branches()) {
            rows.add(List.of(
                    ReportCell.number(index++),
                    ReportCell.text(row.branchName()),
                    ReportCell.text(row.parentBranchId()),
                    ReportCell.money(row.directTotalAmount()),
                    ReportCell.money(row.descendantsTotalAmount()),
                    ReportCell.money(row.recursiveTotalAmount()),
                    ReportCell.money(row.recursiveCashAmount()),
                    ReportCell.money(row.recursiveInKindAmount()),
                    ReportCell.number(row.directContributingMemberCount()),
                    ReportCell.percent(row.sharePercent()),
                    ReportCell.number(row.rank())));
        }

        BranchContributionsReportSummary summary = report.summary();
        List<ReportCell> totals = List.of(
                // the label goes in the wide "Chi / Nhánh" column: a 4pt STT column wraps it letter by letter
                ReportCell.empty(),
                ReportCell.text("TỔNG CỘNG"),
                ReportCell.empty(),
                ReportCell.money(sumDirect(report)),
                ReportCell.money(sumDescendants(report)),
                ReportCell.money(summary.clanTotalAmount()),
                ReportCell.money(summary.clanCashAmount()),
                ReportCell.money(summary.clanInKindAmount()),
                ReportCell.number(totalContributingMembers(report)),
                ReportCell.percent(report.branches().isEmpty() ? BigDecimal.ZERO : new BigDecimal("100.00")),
                ReportCell.empty());

        String scope = report.filters().branchId() != null
                ? "Cây nhánh: " + report.filters().branchId()
                : (report.filters().scopedToOwner() ? "Phạm vi: các chi bạn quản lý" : "Phạm vi: toàn dòng họ");
        List<String> meta = new ArrayList<>();
        meta.add(scope);
        if (report.filters().eventId() != null) {
            meta.add("Sự kiện: " + (report.filters().eventName() != null
                    ? report.filters().eventName() + " (" + report.filters().eventId() + ")"
                    : report.filters().eventId()));
        }
        meta.add("Năm đóng góp: " + (report.filters().year() != null ? report.filters().year() : "tất cả"));
        meta.add("Xuất lúc: " + DATE_TIME_FMT.format(report.generatedAt()));
        meta.add(String.format("Số nhánh: %d • Nhánh có đóng góp: %d • Bình quân mỗi nhánh: %s đ",
                summary.branchCount(), summary.contributingBranchCount(), moneyText(summary.averagePerBranch())));

        return new ReportDocument(
                "bao-cao-dong-gop-theo-nhanh",
                "BÁO CÁO ĐÓNG GÓP THEO NHÁNH VÀ SO SÁNH GIỮA CÁC CHI HỌ",
                meta,
                List.of(new ReportSection("SỐ LIỆU TỪNG CHI VÀ NHÁNH CON", columns, rows, totals)));
    }

    private BigDecimal sumDirect(BranchContributionsReportResponse report) {
        return report.branches().stream()
                .map(BranchContributionReportRow::directTotalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal sumDescendants(BranchContributionsReportResponse report) {
        // Only root rows in the current scope are summed so nested descendant amounts are not double-counted.
        return report.branches().stream()
                .filter(row -> row.depth() == 0)
                .map(BranchContributionReportRow::descendantsTotalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private int totalContributingMembers(BranchContributionsReportResponse report) {
        return report.branches().stream()
                .mapToInt(BranchContributionReportRow::directContributingMemberCount)
                .sum();
    }

    private String moneyText(BigDecimal value) {
        return new java.text.DecimalFormat("#,##0").format(value != null ? value : BigDecimal.ZERO);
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
