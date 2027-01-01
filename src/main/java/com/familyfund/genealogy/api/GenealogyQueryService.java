package com.familyfund.genealogy.api;

import com.familyfund.genealogy.api.dto.BranchHierarchyNodeDto;
import com.familyfund.genealogy.api.dto.BranchSummaryDto;
import com.familyfund.genealogy.api.dto.DeceasedMemberDto;
import com.familyfund.genealogy.api.dto.MemberProfileDetailsDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Public query contract provided by the Genealogy module for other bounded contexts.
 */
public interface GenealogyQueryService {

    /**
     * Checks if a family branch exists in the genealogy tree within the current tenant context.
     *
     * @param branchId ID of the branch to check
     * @return true if the branch exists in the current tenant clan, false otherwise
     * @deprecated Prefer {@link #existsBranch(String, String)} to enforce explicit multi-tenant isolation.
     */
    @Deprecated
    boolean existsBranch(String branchId);

    /**
     * Checks if a family branch exists in the genealogy tree for a specific clan.
     *
     * @param clanId   ID of the clan to check within
     * @param branchId ID of the branch to check
     * @return true if the branch exists in the specified clan, false otherwise
     */
    boolean existsBranch(String clanId, String branchId);

    /**
     * Retrieves the display name of a clan.
     *
     * @param clanId ID of the clan
     * @return optional containing clan name if found
     */
    Optional<String> getClanName(String clanId);

    /**
     * Checks whether the given clan is currently suspended.
     *
     * @param clanId ID of the clan
     * @return true if the clan exists and its status is {@code Suspended}
     */
    boolean isClanSuspended(String clanId);

    /**
     * Retrieves the display name of a family branch.
     *
     * @param clanId   ID of the clan
     * @param branchId ID of the branch
     * @return optional containing branch name if found
     */
    Optional<String> getBranchName(String clanId, String branchId);

    /**
     * Retrieves the sanitized onboarding branch tree for a clan or branch (US-17).
     *
     * @param clanId         ID of the clan
     * @param targetBranchId optional specific target branch to root the tree at, or null for root branch
     * @return lightweight tree node rooted at clan root or target branch
     */
    OnboardingBranchTreeNode getOnboardingBranchTree(String clanId, String targetBranchId);

    /**
     * Retrieves all branch IDs managed by a specific member as representative (including child branches).
     *
     * @param clanId   ID of the clan
     * @param memberId ID of the representative member
     * @return list of managed branch IDs
     */
    List<String> getBranchIdsManagedByMember(String clanId, String memberId);

    /** Checks the union of all represented branches and their descendants in this clan. */
    default boolean isBranchInManagedSubtree(String clanId, String memberId, String branchId) {
        return clanId != null && !clanId.isBlank() && memberId != null && !memberId.isBlank()
                && branchId != null && !branchId.isBlank()
                && getBranchIdsManagedByMember(clanId, memberId).contains(branchId.trim());
    }

    /**
     * Finds summary profile of a member including their name and owning clan tenancy.
     *
     * @param memberId ID of the member
     * @return Optional containing summary details if found
     */
    Optional<MemberSummaryDto> findMemberSummary(String memberId);

    /**
     * Batch variant of {@link #findMemberSummary(String)} used by report endpoints to resolve contributor names
     * without one query per row (US-68).
     *
     * @param memberIds member ids to resolve
     * @return map of memberId to summary; ids that do not exist are absent from the map
     */
    Map<String, MemberSummaryDto> findMemberSummaries(java.util.Collection<String> memberIds);

    /**
     * Retrieves all living, non-placeholder member IDs belonging to a specific branch within a clan.
     *
     * @param clanId   ID of the clan
     * @param branchId ID of the branch
     * @return list of active member IDs in the branch
     */
    List<String> getMemberIdsByBranch(String clanId, String branchId);

    /**
     * Retrieves all member IDs belonging to a specific branch within a clan, including placeholder and deceased
     * members (for historical reports such as US-68 and contribution history).
     *
     * @param clanId   ID of the clan
     * @param branchId ID of the branch
     * @return list of all member IDs in the branch
     */
    List<String> getAllMemberIdsByBranch(String clanId, String branchId);

    /**
     * Finds branch summary details by branch ID and clan ID.
     */
    Optional<BranchSummaryDto> findBranchByIdAndClanId(String branchId, String clanId);

    /**
     * Retrieves all branches of a clan with their current representative details.
     */
    List<BranchSummaryDto> findAllBranchesByClanId(String clanId);

    /**
     * Retrieves all living members belonging to a clan.
     */
    List<MemberSummaryDto> findAllAliveMembersByClanId(String clanId);

    /**
     * Deceased members of one clan that carry a lunar death-anniversary string (US-40).
     *
     * @param clanId tenant clan
     * @return candidates of the daily anniversary job, ceremonial fields only
     */
    List<DeceasedMemberDto> findDeceasedMembersWithAnniversary(String clanId);

    /**
     * Deceased members of EVERY clan that carry a lunar death-anniversary string.
     *
     * <p>Used by the daily cron pass, which runs outside any request and therefore has no tenant context; the
     * caller groups the result by {@code clanId}.</p>
     *
     * @return every candidate in the database
     */
    List<DeceasedMemberDto> findAllDeceasedMembersWithAnniversary();

    /**
     * Checks if a member is currently assigned as representative of any branch in the clan.
     */
    boolean isMemberRepresentativeOfAnyBranch(String memberId, String clanId);

    /**
    /**
     * Retrieves the beneficiary banking configuration of a clan for VietQR dynamic payments.
     *
     * @param clanId ID of the clan
     * @return Optional containing ClanBankingInfoDto if clan exists
     */
    Optional<com.familyfund.genealogy.api.dto.ClanBankingInfoDto> getClanBankingInfo(String clanId);

    /**
     * Retrieves the hierarchical branch subtree rooted at {@code rootBranchId} within {@code clanId}
     * using PostgreSQL Recursive CTE (US-11).
     *
     * @param clanId       ID of the clan
     * @param rootBranchId ID of the root branch of the subtree
     * @return Optional containing the hierarchical subtree node if the branch exists
     */
    Optional<BranchHierarchyNodeDto> findBranchSubtree(String clanId, String rootBranchId);

    /**
     * Loads the whole branch forest of a clan (US-69): every root branch of {@code clanId} with its descendants nested
     * under {@link BranchHierarchyNodeDto#childBranches()}.
     *
     * <p>Complements {@link #findBranchSubtree(String, String)}: reports that compare branches against each other need
     * the clan-wide population, not a single subtree, and must not walk {@code family_branches} from another module.
     * Branches whose parent is missing from the clan (data repair leftovers) are returned as extra roots so no branch
     * silently disappears from a report.</p>
     *
     * @param clanId tenant clan
     * @return one entry per root branch; empty when the clan has no branch
     */
    List<BranchHierarchyNodeDto> findBranchForest(String clanId);

    /**
     * Executes the recursive contribution calculation {@code FamilyBranch.tinhTongDongGopDeQuy(maSuKien)}
     * on the {@code FamilyBranch} (`NhanhGiaDinh`) hierarchy loaded via PostgreSQL Recursive CTE (US-11).
     *
     * @param clanId                    ID of the clan
     * @param rootBranchId              ID of the branch to calculate recursive contributions for
     * @param maSuKien                  Event ID (or null for all events)
     * @param directBranchContributions Map of {@code branchId -> directContributionAmount} from CONTRIBUTION_MEMBER_DETAIL
     * @return Total recursive contribution amount of the branch and all its descendant branches
     */
    BigDecimal tinhTongDongGopDeQuy(
            String clanId,
            String rootBranchId,
            String maSuKien,
            Map<String, BigDecimal> directBranchContributions
    );

    /**
     * Finds full demographic profile details of a member (US-22).
     *
     * @param memberId ID of the member
     * @return Optional containing demographic details if found
     */
    Optional<MemberProfileDetailsDto> findMemberProfileDetails(String memberId);
}
