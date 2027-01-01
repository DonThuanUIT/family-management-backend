package com.familyfund.genealogy.internal.service;

import com.familyfund.core.audit.annotation.Audited;
import com.familyfund.core.audit.model.AuditAction;
import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.InvalidGenerationException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.security.AccountAccess;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import org.springframework.security.access.AccessDeniedException;
import com.familyfund.genealogy.internal.dto.request.CreateChildBranchRequest;
import com.familyfund.genealogy.internal.dto.request.UpdateBranchRequest;
import com.familyfund.genealogy.internal.dto.request.UpdateRootBranchRequest;
import com.familyfund.genealogy.internal.dto.response.BranchDetailResponse;
import com.familyfund.genealogy.internal.dto.response.BranchTreeNodeResponse;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.mapper.BranchMapper;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import com.familyfund.genealogy.internal.util.BranchIdGenerator;
import com.familyfund.genealogy.internal.validator.GenealogyValidator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class GenealogyServiceImpl implements GenealogyService {

    private final FamilyBranchRepository branchRepository;
    private final MemberRepository memberRepository;
    private final ClanRepository clanRepository;
    private final GenealogyValidator genealogyValidator;
    private final BranchMapper branchMapper;
    private final BranchIdGenerator branchIdGenerator;
    private final CurrentUserProvider currentUserProvider;
    private final AccountAccess accountAccess;
    private final GenealogyQueryService genealogyQueryService;

    @Override
    @Transactional(readOnly = true)
    public BranchDetailResponse getRootBranch() {
        String clanId = TenantContext.getClanId();
        Clan clan = clanRepository.findById(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Clan not found with ID: " + clanId));

        FamilyBranch rootBranch = branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Root branch not found for clan: " + clanId));
        return branchMapper.toDetailResponse(rootBranch, clan.getClanName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(action = AuditAction.UPDATE, entityType = AuditEntityType.BRANCH, entityId = "'ROOT'", description = "Cập nhật thông tin nhánh gốc (Đại Tôn)")
    public BranchDetailResponse updateRootBranch(UpdateRootBranchRequest request) {
        String clanId = TenantContext.getClanId();
        Clan clan = clanRepository.findById(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Clan not found with ID: " + clanId + ". Please create clan first."));

        FamilyBranch rootBranch = branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc(clanId)
                .orElseGet(() -> FamilyBranch.builder()
                        .branchId(branchIdGenerator.generate())
                        .clanId(clanId)
                        .generationLevel(1)
                        .parentBranch(null)
                        .build());

        // Business rule: Root branch must have generation_level = 1 and no parent branch
        if (rootBranch.getParentBranch() != null || rootBranch.getGenerationLevel() != 1) {
            throw new BusinessRuleException("This branch is not a valid root branch of the clan");
        }

        rootBranch.setClanId(clanId);
        rootBranch.setBranchName(request.branchName().trim());

        if (request.description() != null) {
            String cleanDesc = request.description().trim();
            rootBranch.setDescription(cleanDesc.isEmpty() ? null : cleanDesc);
        }

        if (request.representativeId() != null && !request.representativeId().trim().isEmpty()) {
            assignBranchRepresentative(
                    clanId,
                    rootBranch,
                    request.representativeId().trim(),
                    request.transferRepresentative(),
                    request.previousBranchReplacementRepresentativeId()
            );
        } else {
            rootBranch.setRepresentative(null);
        }

        FamilyBranch saved = branchRepository.save(rootBranch);
        return branchMapper.toDetailResponse(saved, clan.getClanName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(action = AuditAction.CREATE, entityType = AuditEntityType.BRANCH, entityId = "#result.branchId", description = "Tạo mới chi nhánh con")
    public BranchDetailResponse createChildBranch(CreateChildBranchRequest request) {
        String clanId = TenantContext.getClanId();
        Clan clan = clanRepository.findById(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Clan not found with ID: " + clanId));

        FamilyBranch parent = branchRepository.findByClanIdAndBranchId(clanId, request.parentBranchId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Parent branch not found with ID: " + request.parentBranchId() + " in clan: " + clanId
                ));

        if (currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)
                && !currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)
                && !currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            String memberId = currentUserProvider.currentMemberId().orElse("");
            if (request.representativeId() != null && !request.representativeId().isBlank()) {
                var representative = memberRepository.findById(request.representativeId().trim())
                        .orElseThrow(() -> new ResourceNotFoundException("Representative not found"));
                if (representative.getBranch() == null || !clanId.equals(representative.getBranch().getClanId())
                        || !genealogyQueryService.isBranchInManagedSubtree(
                                clanId, memberId, representative.getBranch().getBranchId())) {
                    throw new AccessDeniedException(
                            "Branch head can only assign a representative from their managed subtree");
                }
            }
        }

        // Cycle check within clan
        genealogyValidator.validateNoCycles(clanId, null, request.parentBranchId());
        int childGenerationLevel = parent.getGenerationLevel() + 1;

        FamilyBranch childBranch = FamilyBranch.builder()
                .branchId(branchIdGenerator.generate())
                .clanId(clanId)
                .branchName(request.branchName().trim())
                .generationLevel(childGenerationLevel)
                .parentBranch(parent)
                .description(request.description() != null && !request.description().trim().isEmpty() ? request.description().trim() : null)
                .build();

        if (request.representativeId() != null && !request.representativeId().trim().isEmpty()) {
            assignBranchRepresentative(
                    clanId,
                    childBranch,
                    request.representativeId().trim(),
                    false,
                    null
            );
        }

        FamilyBranch saved = branchRepository.save(childBranch);
        return branchMapper.toDetailResponse(saved, clan.getClanName());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(action = AuditAction.UPDATE, entityType = AuditEntityType.BRANCH, entityId = "#branchId", description = "Cập nhật chi nhánh gia phả")
    public BranchDetailResponse updateBranch(String branchId, UpdateBranchRequest request) {
        String clanId = TenantContext.getClanId();
        FamilyBranch branch = branchRepository.findByClanIdAndBranchId(clanId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found with ID: " + branchId + " in clan: " + clanId));

        if (currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)
                && !currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)
                && !currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            String parentId = branch.getParentBranch() == null ? null : branch.getParentBranch().getBranchId();
            String representativeId = branch.getRepresentative() == null ? "" : branch.getRepresentative().getMemberId();
            boolean reparenting = request.parentBranchId() != null && !request.parentBranchId().isBlank()
                    && !request.parentBranchId().equals(parentId);
            boolean changingRepresentative = request.representativeId() != null
                    && !request.representativeId().trim().equals(representativeId);
            if (changingRepresentative) {
                throw new AccessDeniedException("Chỉ Trưởng tộc hoặc quản trị viên được đổi người đại diện");
            }
            if (reparenting && (request.parentBranchId() == null
                    || !genealogyQueryService.isBranchInManagedSubtree(clanId,
                            currentUserProvider.currentMemberId().orElse(""), request.parentBranchId()))) {
                throw new AccessDeniedException("Trưởng nhánh chỉ được điều chuyển nhánh trong phạm vi subtree mình quản lý");
            }
        }

        // If reparenting
        if (request.parentBranchId() != null && !request.parentBranchId().trim().isEmpty()) {
            String currentParentId = branch.getParentBranch() != null ? branch.getParentBranch().getBranchId() : null;
            if (!request.parentBranchId().equals(currentParentId)) {
                // Cannot assign parent to root branch
                if (branch.getParentBranch() == null && branch.getGenerationLevel() == 1) {
                    throw new BusinessRuleException("Cannot assign parent branch to the root branch of the clan");
                }

                // 1. Verify and fetch new parent branch within the same clan FIRST
                FamilyBranch newParent = branchRepository.findByClanIdAndBranchId(clanId, request.parentBranchId())
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "New parent branch not found with ID: " + request.parentBranchId() + " in clan: " + clanId
                        ));

                // 2. Check closed cycle within the clan
                genealogyValidator.validateNoCycles(clanId, branchId, request.parentBranchId());

                if (newParent.getGenerationLevel() == null) {
                    throw new BusinessRuleException("Parent branch generation level cannot be null");
                }

                int newGenLevel = newParent.getGenerationLevel() + 1;
                int delta = newGenLevel - branch.getGenerationLevel();
                branch.setParentBranch(newParent);
                branch.setGenerationLevel(newGenLevel);

                // Cascade update generation levels for all descendants and their members
                if (delta != 0) {
                    cascadeUpdateGenerationLevel(clanId, branch, delta);
                }
            }
        }

        if (request.branchName() != null) {
            if (request.branchName().trim().isEmpty()) {
                throw new BusinessRuleException("Branch name cannot be blank");
            }
            branch.setBranchName(request.branchName().trim());
        }
        if (request.description() != null) {
            String cleanDesc = request.description().trim();
            branch.setDescription(cleanDesc.isEmpty() ? null : cleanDesc);
        }

        // Representative handling:
        // - If non-empty string provided -> assign representative (must belong to this clan)
        // - If empty string ("") provided -> unassign current representative
        // - If null -> keep current representative unchanged
        if (request.representativeId() != null) {
            if (!request.representativeId().trim().isEmpty()) {
                assignBranchRepresentative(
                        clanId,
                        branch,
                        request.representativeId().trim(),
                        request.transferRepresentative(),
                        request.previousBranchReplacementRepresentativeId()
                );
            } else {
                String oldRepId = branch.getRepresentative() != null
                        ? branch.getRepresentative().getMemberId()
                        : null;
                branch.setRepresentative(null);
                if (oldRepId != null && accountAccess != null) {
                    boolean isRoot = branch.getParentBranch() == null
                            && Integer.valueOf(1).equals(branch.getGenerationLevel());
                    if (!isRoot) {
                        accountAccess.syncLeadershipRole(clanId, oldRepId, null, SystemRoles.BRANCH_HEAD);
                    }
                }
            }
        }

        FamilyBranch saved = branchRepository.save(branch);
        Clan clan = clanRepository.findById(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Clan not found with ID: " + clanId));
        return branchMapper.toDetailResponse(saved, clan.getClanName());
    }

    private void assignBranchRepresentative(
            String clanId,
            FamilyBranch targetBranch,
            String representativeId,
            Boolean transferRepresentative,
            String replacementRepresentativeId
    ) {
        Member rep = memberRepository.findByBranch_ClanIdAndMemberId(clanId, representativeId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy thành viên đại diện với mã: " + representativeId
                ));

        validateEligibleRepresentative(clanId, rep, "người đại diện");

        String currentBranchId = targetBranch.getBranchId();
        String oldTargetRepId = targetBranch.getRepresentative() != null
                ? targetBranch.getRepresentative().getMemberId()
                : null;
        boolean targetIsRoot = targetBranch.getParentBranch() == null
                && Integer.valueOf(1).equals(targetBranch.getGenerationLevel());

        List<FamilyBranch> conflictingBranches = branchRepository
                .findByClanIdAndRepresentative_MemberId(clanId, rep.getMemberId())
                .stream()
                .filter(existing -> currentBranchId == null || !existing.getBranchId().equals(currentBranchId))
                .toList();

        if (!conflictingBranches.isEmpty()) {
            FamilyBranch previousBranch = conflictingBranches.get(0);
            if (!Boolean.TRUE.equals(transferRepresentative)) {
                throw new BusinessRuleException(String.format(
                        "Thành viên \"%s\" hiện đang là người đại diện của \"%s\". Vui lòng xác nhận chuyển giao đại diện hoặc chọn người kế nhiệm cho \"%s\" trước khi gán sang \"%s\".",
                        rep.getFullName(),
                        previousBranch.getBranchName(),
                        previousBranch.getBranchName(),
                        targetBranch.getBranchName()
                ));
            }

            Member replacement = null;
            if (replacementRepresentativeId != null && !replacementRepresentativeId.trim().isEmpty()) {
                String cleanReplacementId = replacementRepresentativeId.trim();
                if (cleanReplacementId.equals(rep.getMemberId())) {
                    throw new BusinessRuleException("Người kế nhiệm không được trùng với người đang được chuyển giao.");
                }
                replacement = memberRepository.findByBranch_ClanIdAndMemberId(clanId, cleanReplacementId)
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Không tìm thấy người kế nhiệm với mã: " + cleanReplacementId
                        ));
                validateEligibleRepresentative(clanId, replacement, "người kế nhiệm");
                List<FamilyBranch> replacementConflicts = branchRepository
                        .findByClanIdAndRepresentative_MemberId(clanId, replacement.getMemberId())
                        .stream()
                        .filter(b -> !b.getBranchId().equals(previousBranch.getBranchId()))
                        .toList();
                if (!replacementConflicts.isEmpty()) {
                    throw new BusinessRuleException(String.format(
                            "Người kế nhiệm \"%s\" hiện đang là người đại diện của \"%s\". Vui lòng chọn thành viên khác.",
                            replacement.getFullName(),
                            replacementConflicts.get(0).getBranchName()
                    ));
                }
            }

            for (int i = 0; i < conflictingBranches.size(); i++) {
                FamilyBranch conflicting = conflictingBranches.get(i);
                Member assignedReplacement = i == 0 ? replacement : null;
                conflicting.setRepresentative(assignedReplacement);
                branchRepository.save(conflicting);

                if (assignedReplacement != null) {
                    syncMemberBranch(assignedReplacement, conflicting);
                }

                if (accountAccess != null) {
                    boolean conflictingIsRoot = conflicting.getParentBranch() == null
                            && Integer.valueOf(1).equals(conflicting.getGenerationLevel());
                    String conflictingRole = conflictingIsRoot ? SystemRoles.CLAN_HEAD : SystemRoles.BRANCH_HEAD;
                    accountAccess.syncLeadershipRole(
                            clanId,
                            rep.getMemberId(),
                            assignedReplacement != null ? assignedReplacement.getMemberId() : null,
                            conflictingRole
                    );
                }
            }
        }

        targetBranch.setRepresentative(rep);
        syncMemberBranch(rep, targetBranch);

        if (accountAccess != null && !rep.getMemberId().equals(oldTargetRepId)) {
            String targetRole = targetIsRoot ? SystemRoles.CLAN_HEAD : SystemRoles.BRANCH_HEAD;
            accountAccess.syncLeadershipRole(clanId, oldTargetRepId, rep.getMemberId(), targetRole);
        }
    }

    private void validateEligibleRepresentative(String clanId, Member member, String roleLabel) {
        if (Member.STATUS_DECEASED.equalsIgnoreCase(member.getStatus())) {
            throw new BusinessRuleException(String.format(
                    "Không thể chọn thành viên đã mất \"%s\" làm %s.",
                    member.getFullName(),
                    roleLabel
            ));
        }
        if (Boolean.TRUE.equals(member.getIsPlaceholder())
                || (accountAccess != null && !accountAccess.hasActiveAccount(clanId, member.getMemberId()))) {
            throw new BusinessRuleException(String.format(
                    "Thành viên \"%s\" chưa có tài khoản đã kích hoạt. Vui lòng mời thành viên kích hoạt tài khoản trước khi chỉ định làm %s.",
                    member.getFullName(),
                    roleLabel
            ));
        }
    }

    private void syncMemberBranch(Member member, FamilyBranch targetBranch) {
        if (targetBranch == null || targetBranch.getBranchId() == null) {
            return;
        }
        if (member.getBranch() == null || !targetBranch.getBranchId().equals(member.getBranch().getBranchId())) {
            member.setBranch(targetBranch);
            memberRepository.save(member);
        }
    }

    private void cascadeUpdateGenerationLevel(String clanId, FamilyBranch current, int delta) {
        // Update member generations for current branch
        List<Member> members = memberRepository.findByBranch_ClanIdAndBranch_BranchId(clanId, current.getBranchId());
        for (Member member : members) {
            member.setGeneration(member.getGeneration() + delta);
        }

        List<FamilyBranch> children = branchRepository.findByClanIdAndParentBranch_BranchId(clanId, current.getBranchId());
        for (FamilyBranch child : children) {
            child.setGenerationLevel(child.getGenerationLevel() + delta);
            cascadeUpdateGenerationLevel(clanId, child, delta);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public BranchTreeNodeResponse getBranchTree() {
        String clanId = TenantContext.getClanId();
        Clan clan = clanRepository.findById(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Clan not found with ID: " + clanId));

        // 1. Fetch all branches of the clan with representative in 1 single query
        List<FamilyBranch> allBranches = branchRepository.findAllByClanIdWithRepresentative(clanId);
        if (allBranches.isEmpty()) {
            return null;
        }

        // 2. Locate the root branch (parentBranch == null)
        FamilyBranch root = allBranches.stream()
                .filter(b -> b.getParentBranch() == null)
                .findFirst()
                .orElse(null);
        if (root == null) {
            return null;
        }

        // 3. Aggregate member counts per branch in 1 single GROUP BY query
        Map<String, Integer> memberCountMap = memberRepository.countMembersByBranchForClan(clanId).stream()
                .collect(Collectors.toMap(
                        row -> (String) row[0],
                        row -> ((Number) row[1]).intValue(),
                        (existing, replacement) -> existing
                ));

        // 4. Group child branches by parentBranchId in-memory with deterministic ordering
        Map<String, List<FamilyBranch>> childrenByParentId = allBranches.stream()
                .filter(b -> b.getParentBranch() != null)
                .collect(Collectors.groupingBy(
                        b -> b.getParentBranch().getBranchId(),
                        LinkedHashMap::new,
                        Collectors.toList()
                ));

        // 5. Build tree recursively entirely IN-MEMORY (0 extra database queries!)
        return buildTreeNodeInMemory(root, childrenByParentId, memberCountMap, clan.getClanName());
    }

    private BranchTreeNodeResponse buildTreeNodeInMemory(
            FamilyBranch branch,
            Map<String, List<FamilyBranch>> childrenByParentId,
            Map<String, Integer> memberCountMap,
            String clanName
    ) {
        int memberCount = memberCountMap.getOrDefault(branch.getBranchId(), 0);
        List<FamilyBranch> children = childrenByParentId.getOrDefault(branch.getBranchId(), Collections.emptyList());

        List<BranchTreeNodeResponse> childNodes = children.stream()
                .map(child -> buildTreeNodeInMemory(child, childrenByParentId, memberCountMap, clanName))
                .toList();

        return branchMapper.toTreeNodeResponse(branch, clanName, memberCount, childNodes);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(action = AuditAction.DELETE, entityType = AuditEntityType.BRANCH, entityId = "#branchId", description = "Xóa chi nhánh gia phả")
    public void deleteBranch(String branchId) {
        String clanId = TenantContext.getClanId();
        FamilyBranch branch = branchRepository.findByClanIdAndBranchId(clanId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found with ID: " + branchId + " in clan: " + clanId));

        if (branch.getParentBranch() == null && branch.getGenerationLevel() == 1) {
            throw new BusinessRuleException("Cannot delete the root branch of the clan");
        }

        if (branchRepository.existsByClanIdAndParentBranch_BranchId(clanId, branchId)) {
            throw new BusinessRuleException(
                    "Cannot delete a branch that has child branches. Please reassign or delete child branches first."
            );
        }

        if (memberRepository.existsByBranch_ClanIdAndBranch_BranchId(clanId, branchId)) {
            throw new BusinessRuleException(
                    "Cannot delete a branch that has associated family members. Please reassign members to another branch first."
            );
        }

        if (branch.getRepresentative() != null) {
            throw new BusinessRuleException(
                    "Không thể xóa chi nhánh đang có Trưởng chi đại diện. Vui lòng thu hồi vai trò Trưởng chi trước khi xóa."
            );
        }

        branchRepository.delete(branch);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(action = AuditAction.UPDATE, entityType = AuditEntityType.MEMBER, entityId = "#memberId", description = "Điều chuyển thành viên sang chi nhánh khác")
    public void assignMemberToBranch(String memberId, String branchId) {
        String clanId = TenantContext.getClanId();
        Member member = memberRepository.findByBranch_ClanIdAndMemberId(clanId, memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + memberId + " in clan: " + clanId));

        FamilyBranch branch = branchRepository.findByClanIdAndBranchId(clanId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found with ID: " + branchId + " in clan: " + clanId));

        // Validate member generation is not less than branch generation level
        if (member.getGeneration() < branch.getGenerationLevel()) {
            throw new InvalidGenerationException(
                    "Generation level mismatch: Member generation (" + member.getGeneration() +
                            ") cannot be less than branch generation level (" + branch.getGenerationLevel() + ")"
            );
        }

        member.setBranch(branch);
        memberRepository.save(member);
    }
}
