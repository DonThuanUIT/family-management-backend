package com.familyfund.genealogy.internal.repository;

import com.familyfund.genealogy.internal.entity.Member;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.Optional;

@Repository
public interface MemberRepository extends JpaRepository<Member, String> {
    // Basic member report access, without coupling genealogy to event implementation classes.
    @Query(value = """
        SELECT EXISTS (SELECT 1 FROM event_personnel p
          JOIN events e ON e.event_id=p.event_id
          WHERE e.clan_id=:clanId AND p.member_id=:caller AND e.status <> 'Closed'
            AND p.event_role IN ('HeadOfOrganizer','OrganizerMember'))
        """, nativeQuery = true)
    boolean isReportOrganizer(@Param("clanId") String clanId, @Param("caller") String caller);

    // Per-target organizer read scope: an active registration in an event the caller organizes.
    @Query(value = """
        SELECT DISTINCT target.member_id FROM members target
        JOIN family_branches b ON b.branch_id=target.branch_id
        JOIN family_registrations r ON r.representative_member_id=target.member_id
          OR EXISTS (SELECT 1 FROM registration_member_details d WHERE d.registration_id=r.registration_id AND d.member_id=target.member_id)
        JOIN events e ON e.event_id=r.event_id AND e.clan_id=b.clan_id
        JOIN event_personnel p ON p.event_id=e.event_id AND p.member_id=:caller
        WHERE b.clan_id=:clanId AND e.status<>'Closed' AND r.status<>'Cancelled'
          AND p.event_role IN ('HeadOfOrganizer','OrganizerMember')
        """, nativeQuery = true)
    Set<String> organizerContactMemberIds(@Param("clanId") String clanId, @Param("caller") String caller);


    @Query("""
            SELECT COUNT(m) > 0 FROM Member m WHERE m.branch.clanId = :clanId
              AND m.memberId <> :memberId AND LOWER(m.fullName) = LOWER(:fullName)
              AND m.gender = :gender AND m.generation = :generation
              AND (m.dateOfBirth = :dateOfBirth OR (m.dateOfBirth IS NULL AND CAST(:dateOfBirth AS date) IS NULL))
            """)
    boolean existsDuplicateDemographics(String clanId, String memberId, String fullName,
                                       String gender, Integer generation, LocalDate dateOfBirth);

    // Explicit column allowlist avoids flushing stale values of unrelated entity attributes.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Member m SET m.fullName = :fullName, m.dateOfBirth = :dateOfBirth,
              m.gender = :gender, m.generation = :generation
            WHERE m.memberId = :memberId AND m.branch.clanId = :clanId AND m.branch.branchId = :branchId
            """)
    int updateDemographics(String clanId, String memberId, String branchId, String fullName,
                           LocalDate dateOfBirth, String gender, Integer generation);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Member m SET m.fullName = :fullName, m.dateOfBirth = :dateOfBirth,
              m.gender = :gender, m.generation = :generation, m.parentMemberId = :parentMemberId
            WHERE m.memberId = :memberId AND m.branch.clanId = :clanId AND m.branch.branchId = :branchId
            """)
    int updateDemographicsWithParent(String clanId, String memberId, String branchId, String fullName,
                                     LocalDate dateOfBirth, String gender, Integer generation, String parentMemberId);

    /**
     * Every member whose life status is {@code Deceased} and who carries a lunar anniversary string — the input of
     * the daily death-anniversary job (US-40) and of the "upcoming anniversaries" API.
     */
    List<Member> findAllByStatusAndDeathDateLunarIsNotNull(String status);


    // Global uniqueness guard for MemberIdGenerator: members.member_id is a clan-agnostic PRIMARY KEY
    boolean existsByMemberId(String memberId);

    @Query("SELECT m.memberId FROM Member m WHERE m.memberId IN :memberIds")
    List<String> findExistingMemberIds(@Param("memberIds") java.util.Collection<String> memberIds);

    // Multi-tenant scoped queries
    Optional<Member> findByBranch_ClanIdAndMemberId(String clanId, String memberId);

    boolean existsByBranch_ClanIdAndMemberId(String clanId, String memberId);

    List<Member> findByBranch_ClanId(String clanId);

    boolean existsByBranch_ClanIdAndBranch_BranchId(String clanId, String branchId);

    List<Member> findByBranch_ClanIdAndBranch_BranchId(String clanId, String branchId);

    // Duplicate profile detection within one clan: same name (case-insensitive), gender, generation, date of birth.
    // Two variants because "date_of_birth = NULL" never matches in SQL.
    boolean existsByBranch_ClanIdAndFullNameIgnoreCaseAndGenderAndGenerationAndDateOfBirth(
            String clanId, String fullName, String gender, Integer generation, LocalDate dateOfBirth);

    boolean existsByBranch_ClanIdAndFullNameIgnoreCaseAndGenderAndGenerationAndDateOfBirthIsNull(
            String clanId, String fullName, String gender, Integer generation);

    @Query("SELECT m.branch.branchId, COUNT(m) FROM Member m WHERE m.branch.clanId = :clanId GROUP BY m.branch.branchId")
    List<Object[]> countMembersByBranchForClan(@Param("clanId") String clanId);

    @Query(value = """
            SELECT m.* FROM members m
            JOIN family_branches b ON m.branch_id = b.branch_id
            WHERE b.clan_id = :clanId
              AND (CAST(:branchId AS text) IS NULL OR m.branch_id = :branchId)
              AND (:generation IS NULL OR m.generation = :generation)
              AND (CAST(:status AS text) IS NULL OR m.status = :status)
              AND (CAST(:memberId AS text) IS NULL OR m.member_id ILIKE CONCAT('%', CAST(:memberId AS text), '%'))
              AND (CAST(:fullName AS text) IS NULL OR unaccent(CAST(m.full_name AS text)) ILIKE unaccent(CAST(CONCAT('%', CAST(:fullName AS text), '%') AS text)))
              AND (CAST(:keyword AS text) IS NULL OR (
                    m.member_id ILIKE CONCAT('%', CAST(:keyword AS text), '%')
                    OR unaccent(CAST(m.full_name AS text)) ILIKE unaccent(CAST(CONCAT('%', CAST(:keyword AS text), '%') AS text))
                    OR unaccent(CAST(b.branch_name AS text)) ILIKE unaccent(CAST(CONCAT('%', CAST(:keyword AS text), '%') AS text))
                  ))
            ORDER BY m.generation ASC, m.member_id ASC
            """, nativeQuery = true)
    List<Member> searchMembers(
            @Param("clanId") String clanId,
            @Param("keyword") String keyword,
            @Param("memberId") String memberId,
            @Param("fullName") String fullName,
            @Param("generation") Integer generation,
            @Param("branchId") String branchId,
            @Param("status") String status
    );
}
