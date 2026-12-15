package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.internal.dto.response.ContributionReportRow;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;
import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.ContributionsReportSummary;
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
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Implementation of {@link ContributionsReportService} (US-68).
 *
 * <p>Read-only and N+1-free on purpose: one page of {@code contributions}, two batch loads of the child tables
 * ({@code findAllById}), one batch of member names ({@code genealogy::api}), one batch of event names
 * ({@code event::api}) and one branch list per clan — constant queries per page whatever the page size.</p>
 *
 * <p>Tenant isolation: contributions only carry {@code event_id}, so the service first resolves the clan's event ids
 * through {@code EventQueryService#findEventIdsByClan} and filters on them. A contribution of another clan can never
 * appear in the page nor in the totals.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContributionsReportServiceImpl implements ContributionsReportService {

    /** JPQL cannot skip an IN clause, so an unfiltered report binds this sentinel with {@code filterMembers = false}. */
    static final String NO_MEMBER_FILTER = "__ALL__";

    /** {@code contribution_date} is a TIMESTAMPTZ, evaluated in the clan timezone. */
    private static final ZoneId CLAN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /**
     * Bind values for the optional date range. PostgreSQL cannot infer the type of a NULL bind that is only used in a
     * {@code (:param IS NULL OR ...)} predicate ("could not determine data type of parameter"), so the service always
     * passes a real instant: the epoch when there is no lower bound and a far-future one when there is no upper bound.
     */
    private static final Instant NO_LOWER_BOUND = Instant.EPOCH;
    private static final Instant NO_UPPER_BOUND = Instant.parse("9999-12-31T23:59:59Z");

    private final ContributionRepository contributionRepository;
    private final CashContributionRepository cashContributionRepository;
    private final InKindContributionRepository inKindContributionRepository;
    private final GenealogyQueryService genealogyQueryService;
    private final EventQueryService eventQueryService;
    private final CurrentUserProvider currentUserProvider;
    private final ContributionsReportExportService exportService;

    /** Page size used while streaming the full filtered set for an export (not the JSON page cap). */
    private static final int EXPORT_PAGE_SIZE = 500;

    /** Upper bound for one export: a bigger report must be narrowed down, we never silently truncate a file. */
    static final long MAX_EXPORT_ROWS = 10_000L;

    @Override
    @Transactional(readOnly = true)
    public ContributionsReportResponse getContributionsList(String eventId,
                                                            LocalDate from,
                                                            LocalDate to,
                                                            String type,
                                                            String branchId,
                                                            int page,
                                                            int size) {
        LocalDate normalizedFrom = from;
        LocalDate normalizedTo = to;
        if (normalizedFrom != null && normalizedTo != null && normalizedFrom.isAfter(normalizedTo)) {
            throw new BadRequestException("'from' phải nhỏ hơn hoặc bằng 'to'");
        }
        ContributionType typeFilter = parseType(type);
        String clanId = TenantContext.getClanId();

        List<String> eventIds = resolveEventIds(clanId, eventId);
        Set<String> branchMemberIds = resolveBranchMemberIds(clanId, branchId);
        if (branchId != null && branchMemberIds.isEmpty()) {
            // A branch without members can only produce an empty report; skip the query entirely.
            return emptyResponse(eventId, normalizedFrom, normalizedTo, typeFilter, branchId, page, size);
        }
        if (eventIds.isEmpty()) {
            return emptyResponse(eventId, normalizedFrom, normalizedTo, typeFilter, branchId, page, size);
        }

        // Visibility: a branch head only sees the donations of the branches they represent; a clan head / admin
        // sees the whole clan. The scope is intersected with the optional branchId filter.
        Set<String> visibilityScope = resolveVisibilityScope(clanId);
        if (visibilityScope != null && visibilityScope.isEmpty()) {
            return emptyResponse(eventId, normalizedFrom, normalizedTo, typeFilter, branchId, page, size);
        }
        Set<String> effectiveMemberIds = intersectScope(visibilityScope, branchMemberIds, branchId != null);
        boolean filterMembers = effectiveMemberIds != null;
        Collection<String> memberIds = filterMembers ? effectiveMemberIds : List.of(NO_MEMBER_FILTER);
        Instant fromInstant = normalizedFrom != null
                ? normalizedFrom.atStartOfDay(CLAN_ZONE).toInstant()
                : NO_LOWER_BOUND;
        Instant toInstant = normalizedTo != null
                ? normalizedTo.plusDays(1).atStartOfDay(CLAN_ZONE).toInstant()
                : NO_UPPER_BOUND;
        boolean filterType = typeFilter != null;

        // ORDER BY lives in the query: an unsorted PageRequest avoids a duplicate sort clause (and a useless sort).
        Pageable unsorted = PageRequest.of(page, size);
        Page<Contribution> pageOfContributions = contributionRepository.searchForReport(
                eventIds, filterType, typeFilter, fromInstant, toInstant, filterMembers, memberIds, unsorted);

        List<ContributionReportRow> rows = toRows(pageOfContributions.getContent(), clanId);
        ContributionsReportSummary summary = summarize(eventIds, typeFilter, fromInstant, toInstant,
                filterMembers, memberIds);

        return new ContributionsReportResponse(
                Instant.now(),
                new ContributionsReportResponse.ReportFilters(eventId, normalizedFrom, normalizedTo,
                        typeFilter != null ? typeFilter.name() : null, branchId),
                summary,
                rows,
                new ContributionsReportResponse.PageMeta(pageOfContributions.getNumber(),
                        pageOfContributions.getSize(),
                        pageOfContributions.getTotalElements(),
                        pageOfContributions.getTotalPages()));
    }

    @Override
    @Transactional(readOnly = true)
    public ContributionsReportExportFile exportContributionsList(String eventId,
                                                                 LocalDate from,
                                                                 LocalDate to,
                                                                 String type,
                                                                 String branchId,
                                                                 String format) {
        // Validate the format before touching the database so a bad value answers 400 even for an empty report.
        String normalizedFormat = ContributionsReportExportService.normalizeFormat(format);

        ContributionsReportResponse firstPage = null;
        List<ContributionReportRow> allRows = new ArrayList<>();
        int page = 0;
        while (true) {
            ContributionsReportResponse current = getContributionsList(
                    eventId, from, to, type, branchId, page, EXPORT_PAGE_SIZE);
            if (firstPage == null) {
                firstPage = current;
                if (current.page().totalElements() > MAX_EXPORT_ROWS) {
                    throw new BadRequestException(String.format(
                            "Báo cáo có %d phiếu, vượt giới hạn xuất %d dòng. Hãy lọc theo sự kiện, khoảng thời gian hoặc chi.",
                            current.page().totalElements(), MAX_EXPORT_ROWS));
                }
            }
            allRows.addAll(current.rows());
            boolean lastPage = current.rows().size() < EXPORT_PAGE_SIZE
                    || (long) (page + 1) * EXPORT_PAGE_SIZE >= current.page().totalElements();
            if (lastPage) {
                break;
            }
            page++;
        }

        // The file carries every row of the filtered set, so the page metadata describes the whole export.
        ContributionsReportResponse fullReport = new ContributionsReportResponse(
                firstPage.generatedAt(),
                firstPage.filters(),
                firstPage.summary(),
                allRows,
                new ContributionsReportResponse.PageMeta(0, allRows.size(), allRows.size(), allRows.isEmpty() ? 0 : 1));
        log.info("Rendering contributions report as {} ({} rows, clan={})", normalizedFormat, allRows.size(),
                TenantContext.getClanId());
        return exportService.export(fullReport, normalizedFormat);
    }

    /**
     * @return {@code null} when the caller may see the whole clan (CLAN_HEAD / ADMIN), otherwise the member ids the
     *         caller is allowed to see (a branch head: the members of the branches they represent).
     */
    private Set<String> resolveVisibilityScope(String clanId) {
        if (currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)
                || currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            return null;
        }
        String callerMemberId = currentUserProvider.currentMemberId()
                .orElseThrow(() -> new AccessDeniedException(
                        "Tài khoản chưa liên kết hồ sơ thành viên, không xem được báo cáo đóng góp"));

        List<String> managedBranches = genealogyQueryService.getBranchIdsManagedByMember(clanId, callerMemberId);
        Set<String> branchIds = new LinkedHashSet<>();
        if (managedBranches != null) {
            managedBranches.stream().filter(id -> id != null && !id.isBlank()).forEach(branchIds::add);
        }
        // A branch head is always allowed to read their own branch, even if the representative link is missing.
        genealogyQueryService.findMemberSummary(callerMemberId)
                .map(MemberSummaryDto::branchId)
                .filter(id -> id != null && !id.isBlank())
                .ifPresent(branchIds::add);

        Set<String> memberIds = new LinkedHashSet<>();
        for (String branchId : branchIds) {
            List<String> ids = genealogyQueryService.getAllMemberIdsByBranch(clanId, branchId);
            if (ids != null) {
                ids.stream().filter(id -> id != null && !id.isBlank()).forEach(memberIds::add);
            }
        }
        return memberIds;
    }

    /**
     * Combines the visibility scope with the requested branch filter.
     *
     * @return {@code null} when nothing restricts the query (whole clan, no branch filter)
     * @throws AccessDeniedException when a branch head asks for a branch they do not represent
     */
    private Set<String> intersectScope(Set<String> visibilityScope, Set<String> branchMemberIds, boolean branchFiltered) {
        if (visibilityScope == null) {
            return branchFiltered ? branchMemberIds : null;
        }
        if (!branchFiltered) {
            return visibilityScope;
        }
        Set<String> intersection = new LinkedHashSet<>(branchMemberIds);
        intersection.retainAll(visibilityScope);
        if (intersection.isEmpty() && !branchMemberIds.isEmpty()) {
            throw new AccessDeniedException("Bạn không có quyền xem báo cáo đóng góp của chi/nhánh này");
        }
        return intersection;
    }

    // ------------------------------------------------------------------ filters

    /** Event filter: one event of the clan, or every event of the clan. */
    private List<String> resolveEventIds(String clanId, String eventId) {
        if (eventId != null && !eventId.isBlank()) {
            EventSummaryDto event = eventQueryService.findEventSummary(eventId.trim())
                    .orElseThrow(() -> new ResourceNotFoundException("Event not found with ID: " + eventId));
            if (event.clanId() != null && !event.clanId().equals(clanId)) {
                throw new ResourceNotFoundException("Event not found with ID: " + eventId);
            }
            return List.of(event.eventId() != null ? event.eventId() : eventId.trim());
        }
        return eventQueryService.findEventIdsByClan(clanId);
    }

    /** Branch filter: the member ids of that branch inside the tenant (empty when the branch has no member). */
    private Set<String> resolveBranchMemberIds(String clanId, String branchId) {
        if (branchId == null || branchId.isBlank()) {
            return Set.of();
        }
        List<String> memberIds = genealogyQueryService.getAllMemberIdsByBranch(clanId, branchId.trim());
        return memberIds == null ? Set.of() : memberIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
    }

    private static ContributionType parseType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String trimmed = type.trim();
        for (ContributionType candidate : ContributionType.values()) {
            if (candidate.name().equalsIgnoreCase(trimmed)) {
                return candidate;
            }
        }
        throw new BadRequestException("Loại đóng góp không hợp lệ: '" + trimmed + "'. Chỉ chấp nhận: Cash, InKind");
    }

    // ------------------------------------------------------------------ mapping

    private List<ContributionReportRow> toRows(List<Contribution> contributions, String clanId) {
        if (contributions.isEmpty()) {
            return List.of();
        }
        List<String> ids = contributions.stream().map(Contribution::getContributionId).toList();

        Map<String, CashContribution> cashById = cashContributionRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(CashContribution::getContributionId, cash -> cash, (a, b) -> a));
        Map<String, InKindContribution> inKindById = inKindContributionRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(InKindContribution::getContributionId, inKind -> inKind, (a, b) -> a));

        Set<String> memberIds = contributions.stream()
                .map(Contribution::getPayerMemberId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        Map<String, MemberSummaryDto> members = genealogyQueryService.findMemberSummaries(memberIds);

        Set<String> eventIds = contributions.stream()
                .map(Contribution::getEventId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
        Map<String, String> eventNames = eventQueryService.findEventNamesByIds(eventIds);

        Map<String, String> branchNames = new HashMap<>();
        genealogyQueryService.findAllBranchesByClanId(clanId).forEach(branch ->
                branchNames.put(branch.branchId(), branch.branchName()));

        List<ContributionReportRow> rows = new ArrayList<>(contributions.size());
        for (Contribution contribution : contributions) {
            CashContribution cash = cashById.get(contribution.getContributionId());
            InKindContribution inKind = inKindById.get(contribution.getContributionId());
            MemberSummaryDto member = members.get(contribution.getPayerMemberId());

            rows.add(new ContributionReportRow(
                    contribution.getContributionId(),
                    contribution.getContributionDate(),
                    contribution.getEventId(),
                    eventNames.getOrDefault(contribution.getEventId(),
                            "Sự kiện " + contribution.getEventId()),
                    contribution.getPayerMemberId(),
                    member != null ? member.fullName() : "Thành viên " + contribution.getPayerMemberId(),
                    member != null ? member.branchId() : null,
                    member != null && member.branchId() != null ? branchNames.get(member.branchId()) : null,
                    contribution.getContributionType(),
                    cash != null ? cash.getAmount() : null,
                    cash != null && cash.getPaymentMethod() != null ? cash.getPaymentMethod().name() : null,
                    cash != null ? cash.getReceiptNumber() : (inKind != null ? inKind.getReceiptNumber() : null),
                    inKind != null ? inKind.getItemName() : null,
                    inKind != null ? inKind.getQuantity() : null,
                    inKind != null ? inKind.getUnit() : null,
                    inKind != null ? inKind.getEstimatedValue() : null,
                    inKind != null ? inKind.getConvertedMonetaryValue() : null,
                    inKind != null && inKind.getConversionMethod() != null
                            ? inKind.getConversionMethod().name() : null,
                    inKind != null
                            ? (inKind.getProcessingStatus() != null
                                    ? inKind.getProcessingStatus().name()
                                    : InKindProcessingStatus.Pending.name())
                            : null,
                    contribution.getTotalMonetaryValue()));
        }
        return rows;
    }

    private ContributionsReportSummary summarize(Collection<String> eventIds,
                                                 ContributionType type,
                                                 Instant fromInstant,
                                                 Instant toInstant,
                                                 boolean filterMembers,
                                                 Collection<String> memberIds) {
        long cashCount = 0;
        long inKindCount = 0;
        BigDecimal cashTotal = BigDecimal.ZERO;
        BigDecimal inKindTotal = BigDecimal.ZERO;

        for (Object[] row : contributionRepository.summarizeForReport(
                eventIds, type != null, type, fromInstant, toInstant, filterMembers, memberIds)) {
            ContributionType rowType = (ContributionType) row[0];
            long count = ((Number) row[1]).longValue();
            BigDecimal sum = row[2] != null ? new BigDecimal(row[2].toString()) : BigDecimal.ZERO;
            if (rowType == ContributionType.Cash) {
                cashCount = count;
                cashTotal = sum;
            } else if (rowType == ContributionType.InKind) {
                inKindCount = count;
                inKindTotal = sum;
            }
        }

        return new ContributionsReportSummary(
                cashCount + inKindCount,
                cashCount,
                inKindCount,
                cashTotal,
                inKindTotal,
                cashTotal.add(inKindTotal));
    }

    private ContributionsReportResponse emptyResponse(String eventId, LocalDate from, LocalDate to,
                                                      ContributionType type, String branchId, int page, int size) {
        return new ContributionsReportResponse(
                Instant.now(),
                new ContributionsReportResponse.ReportFilters(eventId, from, to,
                        type != null ? type.name() : null, branchId),
                new ContributionsReportSummary(0, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO),
                List.of(),
                new ContributionsReportResponse.PageMeta(page, size, 0, 0));
    }
}
