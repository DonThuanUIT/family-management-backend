package com.familyfund.contribution.internal.repository;

import com.familyfund.contribution.api.dto.ContributionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import com.familyfund.contribution.internal.entity.Contribution;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface ContributionRepository extends JpaRepository<Contribution, String> {

    List<Contribution> findByEventId(String eventId);

    List<Contribution> findByPayerMemberId(String payerMemberId);

    List<Contribution> findByPayerMemberIdIn(Collection<String> payerMemberIds);

    List<Contribution> findByContributionIdIn(Collection<String> contributionIds);

    /**
     * One page of the contributions report (US-68), filtered by tenant-scoped event ids, type, date range and — when a
     * branch is selected — the branch's members.
     *
     * <p>{@code filterMembers} exists because JPQL cannot conditionally skip an IN clause: when no branch filter is
     * requested the caller passes a single sentinel id with {@code filterMembers = false}. Rows come back newest first
     * so the report reads chronologically without a client-side sort.</p>
     */
    @Query("""
            SELECT c FROM Contribution c
            WHERE c.eventId IN :eventIds
              AND (:filterType = false OR c.contributionType = :type)
              AND (c.contributionDate >= :fromInstant)
              AND (c.contributionDate < :toInstant)
              AND (:filterMembers = false OR c.payerMemberId IN :memberIds)
            ORDER BY c.contributionDate DESC, c.contributionId DESC
            """)
    Page<Contribution> searchForReport(@Param("eventIds") Collection<String> eventIds,
                                       @Param("filterType") boolean filterType,
                                       @Param("type") ContributionType type,
                                       @Param("fromInstant") Instant fromInstant,
                                       @Param("toInstant") Instant toInstant,
                                       @Param("filterMembers") boolean filterMembers,
                                       @Param("memberIds") Collection<String> memberIds,
                                       Pageable pageable);

    /**
     * Totals of the report across the WHOLE filtered set (not only the current page), grouped by contribution type.
     *
     * <p>{@code contributions.total_monetary_value} already holds the money value of both cash and in-kind rows.
     * In-kind items marked {@code Returned} are excluded from the summary so totals match US-14/US-70.</p>
     *
     * @return rows of {@code [ContributionType, count, sum]} — one per type present in the filter
     */
    @Query("""
            SELECT c.contributionType, COUNT(c), COALESCE(SUM(c.totalMonetaryValue), 0)
            FROM Contribution c
            LEFT JOIN InKindContribution ik ON ik.contributionId = c.contributionId
            WHERE c.eventId IN :eventIds
              AND (:filterType = false OR c.contributionType = :type)
              AND (c.contributionDate >= :fromInstant)
              AND (c.contributionDate < :toInstant)
              AND (:filterMembers = false OR c.payerMemberId IN :memberIds)
              AND (c.contributionType <> com.familyfund.contribution.api.dto.ContributionType.InKind
                   OR ik.processingStatus IS NULL
                   OR ik.processingStatus <> com.familyfund.contribution.api.dto.InKindProcessingStatus.Returned)
            GROUP BY c.contributionType
            """)
    List<Object[]> summarizeForReport(@Param("eventIds") Collection<String> eventIds,
                                      @Param("filterType") boolean filterType,
                                      @Param("type") ContributionType type,
                                      @Param("fromInstant") Instant fromInstant,
                                      @Param("toInstant") Instant toInstant,
                                      @Param("filterMembers") boolean filterMembers,
                                      @Param("memberIds") Collection<String> memberIds);
}
