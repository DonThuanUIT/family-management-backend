package com.familyfund.genealogy.internal.service;

import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.utils.BankBinDirectory;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.OnboardingBranchTreeNode;
import com.familyfund.genealogy.api.dto.BranchHierarchyNodeDto;
import com.familyfund.genealogy.api.dto.BranchSummaryDto;
import com.familyfund.genealogy.api.dto.ClanBankingInfoDto;
import com.familyfund.genealogy.api.dto.DeceasedMemberDto;
import com.familyfund.genealogy.api.dto.MemberProfileDetailsDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Internal service implementation of the GenealogyQueryService public contract.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class GenealogyQueryServiceImpl implements GenealogyQueryService {

    private final FamilyBranchRepository familyBranchRepository;
    private final ClanRepository clanRepository;
    private final MemberRepository memberRepository;

    @Override
    @Deprecated
    public boolean existsBranch(String branchId) {
        if (branchId == null || branchId.isBlank()) {
            return false;
        }
        String clanId = TenantContext.getClanId();
        return existsBranch(clanId, branchId.trim());
    }

    @Override
    public boolean existsBranch(String clanId, String branchId) {
        if (clanId == null || clanId.isBlank() || branchId == null || branchId.isBlank()) {
            return false;
        }
        return familyBranchRepository.existsByClanIdAndBranchId(clanId.trim(), branchId.trim());
    }

    @Override
    public Optional<String> getClanName(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return Optional.empty();
        }
        return clanRepository.findById(clanId.trim())
                .map(Clan::getClanName);
    }

    @Override
    public boolean isClanSuspended(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return false;
        }
        return clanRepository.findById(clanId.trim())
                .map(clan -> "Suspended".equalsIgnoreCase(clan.getClanStatus()))
                .orElse(false);
    }

    @Override
    public Optional<String> getBranchName(String clanId, String branchId) {
        if (clanId == null || clanId.isBlank() || branchId == null || branchId.isBlank()) {
            return Optional.empty();
        }
        return familyBranchRepository.findByClanIdAndBranchId(clanId.trim(), branchId.trim())
                .map(FamilyBranch::getBranchName);
    }

    @Override
    public OnboardingBranchTreeNode getOnboardingBranchTree(String clanId, String targetBranchId) {
        if (clanId == null || clanId.isBlank()) {
            throw new ResourceNotFoundException("Clan", "clanId", clanId);
        }

        Clan clan = clanRepository.findById(clanId.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Clan", "clanId", clanId));

        // 1. Fetch all branches of the clan with representative in 1 single query
        List<FamilyBranch> allBranches = familyBranchRepository.findAllByClanIdWithRepresentative(clanId.trim());
        if (allBranches.isEmpty()) {
            return null;
        }

        // 2. Locate root for this onboarding view:
        FamilyBranch rootBranch;
        if (targetBranchId != null && !targetBranchId.isBlank()) {
            rootBranch = allBranches.stream()
                    .filter(b -> b.getBranchId().equals(targetBranchId.trim()))
                    .findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Nhánh gia phả", "branchId", targetBranchId));
        } else {
            rootBranch = allBranches.stream()
                    .filter(b -> b.getParentBranch() == null)
                    .findFirst()
                    .orElse(null);
        }

        if (rootBranch == null) {
            return null;
        }

        // 3. Group child branches by parentBranchId in-memory
        Map<String, List<FamilyBranch>> childrenByParentId = allBranches.stream()
                .filter(b -> b.getParentBranch() != null)
                .collect(Collectors.groupingBy(
                        b -> b.getParentBranch().getBranchId(),
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        // 4. Count members per branch in 1 single query
        Map<String, Integer> memberCountMap = memberRepository.countMembersByBranchForClan(clanId.trim()).stream()
                .collect(Collectors.toMap(
                        row -> (String) row[0],
                        row -> ((Number) row[1]).intValue(),
                        (existing, replacement) -> existing
                ));

        // 5. Build sanitized onboarding tree recursively in-memory
        return buildOnboardingNodeInMemory(rootBranch, childrenByParentId, memberCountMap, clan.getClanName());
    }

    @Override
    public List<String> getBranchIdsManagedByMember(String clanId, String memberId) {
        if (clanId == null || clanId.isBlank() || memberId == null || memberId.isBlank()) {
            return Collections.emptyList();
        }

        List<FamilyBranch> directlyManaged = familyBranchRepository
                .findByClanIdAndRepresentative_MemberId(clanId.trim(), memberId.trim());

        if (directlyManaged.isEmpty()) {
            return Collections.emptyList();
        }

        List<FamilyBranch> allBranches = familyBranchRepository.findAllByClanIdWithRepresentative(clanId.trim());
        Map<String, List<FamilyBranch>> childrenByParentId = allBranches.stream()
                .filter(b -> b.getParentBranch() != null)
                .collect(Collectors.groupingBy(
                        b -> b.getParentBranch().getBranchId(),
                        Collectors.toList()
                ));

        Set<String> managedIds = new HashSet<>();
        for (FamilyBranch branch : directlyManaged) {
            collectBranchAndDescendants(branch.getBranchId(), childrenByParentId, managedIds);
        }

        return new ArrayList<>(managedIds);
    }

    private void collectBranchAndDescendants(
            String currentBranchId,
            Map<String, List<FamilyBranch>> childrenByParentId,
            Set<String> result
    ) {
        if (!result.add(currentBranchId)) {
            return;
        }
        List<FamilyBranch> children = childrenByParentId.getOrDefault(currentBranchId, Collections.emptyList());
        for (FamilyBranch child : children) {
            collectBranchAndDescendants(child.getBranchId(), childrenByParentId, result);
        }
    }

    private OnboardingBranchTreeNode buildOnboardingNodeInMemory(
            FamilyBranch branch,
            Map<String, List<FamilyBranch>> childrenByParentId,
            Map<String, Integer> memberCountMap,
            String clanName
    ) {
        int memberCount = memberCountMap.getOrDefault(branch.getBranchId(), 0);
        List<FamilyBranch> children = childrenByParentId.getOrDefault(branch.getBranchId(), Collections.emptyList());

        List<OnboardingBranchTreeNode> childNodes = children.stream()
                .map(child -> buildOnboardingNodeInMemory(child, childrenByParentId, memberCountMap, clanName))
                .toList();

        String representativeName = branch.getRepresentative() != null ? branch.getRepresentative().getFullName() : null;

        return OnboardingBranchTreeNode.builder()
                .branchId(branch.getBranchId())
                .clanId(branch.getClanId())
                .clanName(clanName)
                .branchName(branch.getBranchName())
                .generationLevel(branch.getGenerationLevel())
                .parentBranchId(branch.getParentBranch() != null ? branch.getParentBranch().getBranchId() : null)
                .representativeName(representativeName)
                .memberCount(memberCount)
                .children(childNodes)
                .build();
    }

    @Override
    public Optional<MemberSummaryDto> findMemberSummary(String memberId) {
        if (memberId == null || memberId.isBlank()) {
            return Optional.empty();
        }
        return memberRepository.findById(memberId.trim())
                .map(member -> new MemberSummaryDto(
                        member.getMemberId(),
                        member.getFullName(),
                        member.getBranch() != null ? member.getBranch().getClanId() : null,
                        member.getBranch() != null ? member.getBranch().getBranchId() : null
                ));
    }

    @Override
    public List<String> getMemberIdsByBranch(String clanId, String branchId) {
        if (clanId == null || clanId.isBlank() || branchId == null || branchId.isBlank()) {
            return Collections.emptyList();
        }
        return memberRepository.findByBranch_ClanIdAndBranch_BranchId(clanId.trim(), branchId.trim())
                .stream()
                .filter(m -> !Boolean.TRUE.equals(m.getIsPlaceholder()))
                .filter(m -> m.getStatus() == null || Member.STATUS_LIVING.equalsIgnoreCase(m.getStatus()))
                .map(Member::getMemberId)
                .toList();
    }

    @Override
    public List<String> getAllMemberIdsByBranch(String clanId, String branchId) {
        if (clanId == null || clanId.isBlank() || branchId == null || branchId.isBlank()) {
            return Collections.emptyList();
        }
        return memberRepository.findByBranch_ClanIdAndBranch_BranchId(clanId.trim(), branchId.trim())
                .stream()
                .map(Member::getMemberId)
                .toList();
    }

    @Override
    public Optional<BranchSummaryDto> findBranchByIdAndClanId(String branchId, String clanId) {
        if (branchId == null || branchId.isBlank() || clanId == null || clanId.isBlank()) {
            return Optional.empty();
        }
        return familyBranchRepository.findByClanIdAndBranchId(clanId.trim(), branchId.trim())
                .map(this::toBranchSummaryDto);
    }

    @Override
    public List<BranchSummaryDto> findAllBranchesByClanId(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return Collections.emptyList();
        }
        return familyBranchRepository.findAllByClanIdWithRepresentative(clanId.trim())
                .stream()
                .map(this::toBranchSummaryDto)
                .toList();
    }

    @Override
    public List<MemberSummaryDto> findAllAliveMembersByClanId(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return Collections.emptyList();
        }
        return memberRepository.findByBranch_ClanId(clanId.trim())
                .stream()
                .filter(m -> !Boolean.TRUE.equals(m.getIsPlaceholder()))
                .filter(m -> m.getStatus() == null || Member.STATUS_LIVING.equalsIgnoreCase(m.getStatus()))
                .map(m -> new MemberSummaryDto(
                        m.getMemberId(),
                        m.getFullName(),
                        m.getBranch() != null ? m.getBranch().getClanId() : null,
                        m.getBranch() != null ? m.getBranch().getBranchId() : null
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, MemberSummaryDto> findMemberSummaries(java.util.Collection<String> memberIds) {
        if (memberIds == null || memberIds.isEmpty()) {
            return Map.of();
        }
        java.util.Set<String> normalized = memberIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .collect(java.util.stream.Collectors.toSet());
        if (normalized.isEmpty()) {
            return Map.of();
        }
        Map<String, MemberSummaryDto> result = new LinkedHashMap<>();
        memberRepository.findAllById(normalized).forEach(member -> result.put(member.getMemberId(),
                new MemberSummaryDto(
                        member.getMemberId(),
                        member.getFullName(),
                        member.getBranch() != null ? member.getBranch().getClanId() : null,
                        member.getBranch() != null ? member.getBranch().getBranchId() : null)));
        return result;
    }


    @Override
    @Transactional(readOnly = true)
    public List<DeceasedMemberDto> findDeceasedMembersWithAnniversary(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return Collections.emptyList();
        }
        return memberRepository.findByBranch_ClanId(clanId.trim())
                .stream()
                .filter(GenealogyQueryServiceImpl::isAnniversaryCandidate)
                .map(this::toDeceasedMemberDto)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeceasedMemberDto> findAllDeceasedMembersWithAnniversary() {
        return memberRepository.findAllByStatusAndDeathDateLunarIsNotNull(Member.STATUS_DECEASED)
                .stream()
                .filter(GenealogyQueryServiceImpl::isAnniversaryCandidate)
                .map(this::toDeceasedMemberDto)
                .toList();
    }

    /**
     * US-40 candidate: deceased and has a lunar anniversary string.
     *
     * <p>Deliberately does <b>not</b> exclude placeholder profiles ({@code is_placeholder = true}). A placeholder is
     * how every profile created by a manager starts (US-18, and the founding ancestor created at clan bootstrap),
     * so filtering them out is what silently dropped most deceased ancestors from the anniversary pass — including the
     * one whose "Đám giỗ" is the whole point of the feature. Placeholders here are deceased people with a real lunar
     * death date; being unclaimed is irrelevant to whether the family should be reminded.</p>
     */
    private static boolean isAnniversaryCandidate(Member member) {
        return Member.STATUS_DECEASED.equalsIgnoreCase(member.getStatus())
                && member.getDeathDateLunar() != null
                && !member.getDeathDateLunar().isBlank();
    }

    private DeceasedMemberDto toDeceasedMemberDto(Member member) {
        FamilyBranch branch = member.getBranch();
        return DeceasedMemberDto.builder()
                .memberId(member.getMemberId())
                .clanId(branch != null ? branch.getClanId() : null)
                .fullName(member.getFullName())
                .generation(member.getGeneration())
                .branchId(branch != null ? branch.getBranchId() : null)
                .branchName(branch != null ? branch.getBranchName() : null)
                .deathDate(member.getDeathDate())
                .deathDateLunar(member.getDeathDateLunar())
                .build();
    }

    @Override
    public boolean isMemberRepresentativeOfAnyBranch(String memberId, String clanId) {
        if (memberId == null || memberId.isBlank() || clanId == null || clanId.isBlank()) {
            return false;
        }
        return !familyBranchRepository.findByClanIdAndRepresentative_MemberId(clanId.trim(), memberId.trim()).isEmpty();
    }

    @Override
    public Optional<ClanBankingInfoDto> getClanBankingInfo(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return Optional.empty();
        }
        return clanRepository.findById(clanId.trim())
                .map(clan -> new ClanBankingInfoDto(
                        clan.getClanId(),
                        clan.getClanName(),
                        clan.getAncestorName(),
                        clan.getOriginLocation(),
                        clan.getEstablishedYear(),
                        clan.getDescription(),
                        clan.getBankBin(),
                        BankBinDirectory.lookupBankName(clan.getBankBin()),
                        clan.getBankAccountNumber(),
                        clan.getBankAccountName(),
                        clan.getQrTemplate() != null ? clan.getQrTemplate() : "compact2"
                ));
    }

    @Override
    public Optional<BranchHierarchyNodeDto> findBranchSubtree(String clanId, String rootBranchId) {
        if (clanId == null || clanId.isBlank() || rootBranchId == null || rootBranchId.isBlank()) {
            return Optional.empty();
        }
        String normalizedClanId = clanId.trim();
        String normalizedRootId = rootBranchId.trim();

        List<FamilyBranch> subtreeBranches = familyBranchRepository.findSubtreeByClanIdAndRootBranchId(
                normalizedClanId, normalizedRootId
        );
        if (subtreeBranches == null || subtreeBranches.isEmpty()) {
            return Optional.empty();
        }

        FamilyBranch rootBranch = subtreeBranches.stream()
                .filter(b -> normalizedRootId.equals(b.getBranchId()))
                .findFirst()
                .orElse(null);
        if (rootBranch == null) {
            return Optional.empty();
        }

        Map<String, List<FamilyBranch>> childrenByParentId = subtreeBranches.stream()
                .filter(b -> b.getParentBranch() != null && !normalizedRootId.equals(b.getBranchId()))
                .collect(Collectors.groupingBy(
                        b -> b.getParentBranch().getBranchId(),
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        Map<String, Integer> memberCountMap = memberRepository.countMembersByBranchForClan(normalizedClanId).stream()
                .collect(Collectors.toMap(
                        row -> (String) row[0],
                        row -> ((Number) row[1]).intValue(),
                        (existing, replacement) -> existing
                ));

        return Optional.of(buildHierarchyNodeDto(rootBranch, childrenByParentId, memberCountMap, new HashSet<>()));
    }

    @Override
    public List<BranchHierarchyNodeDto> findBranchForest(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return Collections.emptyList();
        }
        String normalizedClanId = clanId.trim();

        List<FamilyBranch> allBranches = familyBranchRepository.findAllByClanIdWithRepresentative(normalizedClanId);
        if (allBranches == null || allBranches.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, FamilyBranch> byId = allBranches.stream()
                .filter(b -> b.getBranchId() != null)
                .collect(Collectors.toMap(FamilyBranch::getBranchId, b -> b, (a, b) -> a, LinkedHashMap::new));

        Map<String, List<FamilyBranch>> childrenByParentId = new LinkedHashMap<>();
        List<FamilyBranch> roots = new ArrayList<>();
        for (FamilyBranch branch : allBranches) {
            String parentId = branch.getParentBranch() != null ? branch.getParentBranch().getBranchId() : null;
            // A parent outside the clan cannot be rendered: keep the branch as its own root instead of dropping it.
            if (parentId == null || !byId.containsKey(parentId) || parentId.equals(branch.getBranchId())) {
                roots.add(branch);
            } else {
                childrenByParentId.computeIfAbsent(parentId, key -> new ArrayList<>()).add(branch);
            }
        }

        Map<String, Integer> memberCountMap = memberRepository.countMembersByBranchForClan(normalizedClanId).stream()
                .collect(Collectors.toMap(
                        row -> (String) row[0],
                        row -> ((Number) row[1]).intValue(),
                        (existing, replacement) -> existing
                ));

        List<BranchHierarchyNodeDto> forest = new ArrayList<>(roots.size());
        for (FamilyBranch root : roots) {
            BranchHierarchyNodeDto node = buildHierarchyNodeDto(root, childrenByParentId, memberCountMap, new HashSet<>());
            if (node != null) {
                forest.add(node);
            }
        }
        return forest;
    }

    @Override
    public BigDecimal tinhTongDongGopDeQuy(
            String clanId,
            String rootBranchId,
            String maSuKien,
            Map<String, BigDecimal> directBranchContributions
    ) {
        if (clanId == null || clanId.isBlank() || rootBranchId == null || rootBranchId.isBlank()) {
            return BigDecimal.ZERO;
        }
        String normalizedClanId = clanId.trim();
        String normalizedRootId = rootBranchId.trim();

        List<FamilyBranch> subtreeBranches = familyBranchRepository.findSubtreeByClanIdAndRootBranchId(
                normalizedClanId, normalizedRootId
        );
        if (subtreeBranches == null || subtreeBranches.isEmpty()) {
            throw new ResourceNotFoundException("Nhánh gia phả", "branchId", normalizedRootId);
        }

        FamilyBranch domainRoot = assembleDomainSubtree(normalizedRootId, subtreeBranches, directBranchContributions, maSuKien);
        if (domainRoot == null) {
            throw new ResourceNotFoundException("Nhánh gia phả", "branchId", normalizedRootId);
        }

        // Gọi trực tiếp giải thuật đệ quy tinhTongDongGopDeQuy(maSuKien) trên thực thể FamilyBranch (NhanhGiaDinh)
        return domainRoot.tinhTongDongGopDeQuy(maSuKien);
    }

    @Override
    public Optional<MemberProfileDetailsDto> findMemberProfileDetails(String memberId) {
        if (memberId == null || memberId.isBlank()) {
            return Optional.empty();
        }
        return memberRepository.findById(memberId.trim())
                .map(member -> new MemberProfileDetailsDto(
                        member.getMemberId(),
                        member.getFullName(),
                        member.getDateOfBirth(),
                        member.getGender(),
                        member.getGeneration(),
                        member.getBranch() != null ? member.getBranch().getClanId() : null,
                        member.getBranch() != null ? member.getBranch().getBranchId() : null,
                        member.getBranch() != null ? member.getBranch().getBranchName() : null
                ));
    }

    private FamilyBranch assembleDomainSubtree(
            String rootBranchId,
            List<FamilyBranch> subtreeBranches,
            Map<String, BigDecimal> directBranchContributions,
            String maSuKien
    ) {
        Map<String, FamilyBranch> detachedNodes = new LinkedHashMap<>();
        for (FamilyBranch entity : subtreeBranches) {
            BigDecimal directAmount = (directBranchContributions != null)
                    ? directBranchContributions.getOrDefault(entity.getBranchId(), BigDecimal.ZERO)
                    : BigDecimal.ZERO;

            FamilyBranch copy = FamilyBranch.builder()
                    .branchId(entity.getBranchId())
                    .clanId(entity.getClanId())
                    .branchName(entity.getBranchName())
                    .generationLevel(entity.getGenerationLevel())
                    .description(entity.getDescription())
                    .representative(entity.getRepresentative())
                    .childBranches(new ArrayList<>())
                    .build();
            copy.ganDongGopTrucTiep(maSuKien, directAmount);
            detachedNodes.put(entity.getBranchId(), copy);
        }

        for (FamilyBranch entity : subtreeBranches) {
            if (!rootBranchId.equals(entity.getBranchId()) && entity.getParentBranch() != null) {
                String parentId = entity.getParentBranch().getBranchId();
                FamilyBranch parentCopy = detachedNodes.get(parentId);
                FamilyBranch childCopy = detachedNodes.get(entity.getBranchId());
                if (parentCopy != null && childCopy != null) {
                    childCopy.setParentBranch(parentCopy);
                    parentCopy.getChildBranches().add(childCopy);
                }
            }
        }

        return detachedNodes.get(rootBranchId);
    }

    private BranchHierarchyNodeDto buildHierarchyNodeDto(
            FamilyBranch branch,
            Map<String, List<FamilyBranch>> childrenByParentId,
            Map<String, Integer> memberCountMap,
            Set<String> visited
    ) {
        if (branch.getBranchId() == null || !visited.add(branch.getBranchId())) {
            return null;
        }
        int directMemberCount = memberCountMap.getOrDefault(branch.getBranchId(), 0);
        List<FamilyBranch> children = childrenByParentId.getOrDefault(branch.getBranchId(), Collections.emptyList());

        List<BranchHierarchyNodeDto> childDtos = new ArrayList<>();
        for (FamilyBranch child : children) {
            BranchHierarchyNodeDto childDto = buildHierarchyNodeDto(child, childrenByParentId, memberCountMap, visited);
            if (childDto != null) {
                childDtos.add(childDto);
            }
        }

        String repId = branch.getRepresentative() != null ? branch.getRepresentative().getMemberId() : null;
        String repName = branch.getRepresentative() != null ? branch.getRepresentative().getFullName() : null;
        String parentId = branch.getParentBranch() != null ? branch.getParentBranch().getBranchId() : null;

        return new BranchHierarchyNodeDto(
                branch.getBranchId(),
                branch.getClanId(),
                branch.getBranchName(),
                branch.getGenerationLevel(),
                parentId,
                repId,
                repName,
                branch.getDescription(),
                directMemberCount,
                childDtos
        );
    }

    private BranchSummaryDto toBranchSummaryDto(FamilyBranch branch) {
        String repId = branch.getRepresentative() != null ? branch.getRepresentative().getMemberId() : null;
        String repName = branch.getRepresentative() != null ? branch.getRepresentative().getFullName() : null;
        return new BranchSummaryDto(
                branch.getBranchId(),
                branch.getClanId(),
                branch.getBranchName(),
                branch.getGenerationLevel(),
                repId,
                repName
        );
    }
}
