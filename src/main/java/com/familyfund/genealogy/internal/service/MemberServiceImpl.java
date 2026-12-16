package com.familyfund.genealogy.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.DuplicateResourceException;
import com.familyfund.core.exception.InvalidGenerationException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.event.MemberLifeStatusChangedEvent;
import com.familyfund.genealogy.internal.dto.request.CreateMemberRequest;
import com.familyfund.genealogy.internal.dto.request.MemberSearchCriteria;
import com.familyfund.genealogy.internal.dto.request.UpdateLifeStatusRequest;
import com.familyfund.genealogy.internal.dto.request.UpdateMemberDemographicsRequest;
import com.familyfund.genealogy.internal.security.MemberDemographicsAuthorization;
import com.familyfund.genealogy.internal.dto.response.MemberResponse;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.entity.MemberPrivacySetting;
import com.familyfund.genealogy.internal.mapper.MemberMapper;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberPrivacySettingRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import com.familyfund.genealogy.internal.security.MemberPrivacyPolicy;
import com.familyfund.genealogy.internal.security.PrivacyEvaluationContext;
import com.familyfund.genealogy.internal.util.MemberIdGenerator;
import com.familyfund.genealogy.internal.util.VietnameseLunarCalendarConverter;
import com.familyfund.genealogy.internal.util.VietnameseLunarDate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MemberServiceImpl implements MemberService {

    static final int MAX_MEMBER_ID_ATTEMPTS = 5;
    /** family_branches.branch_id / members.branch_id are VARCHAR(20). */
    static final int BRANCH_ID_MAX_LENGTH = 20;

    private final com.familyfund.core.security.AccountAccess accountAccess;
    private final MemberRepository memberRepository;
    private final FamilyBranchRepository branchRepository;
    private final ClanRepository clanRepository;
    private final MemberMapper memberMapper;
    private final MemberIdGenerator memberIdGenerator;
    private final CurrentUserProvider currentUserProvider;
    private final MemberPrivacySettingRepository privacySettingRepository;
    private final MemberPrivacyPolicy memberPrivacyPolicy;
    private final GenealogyQueryService genealogyQueryService;
    private final VietnameseLunarCalendarConverter lunarCalendarConverter;
    private final ApplicationEventPublisher eventPublisher;
    private final MemberDemographicsAuthorization demographicsAuthorization;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MemberResponse updateContact(String memberId,
            com.familyfund.genealogy.internal.dto.request.UpdateMemberContactRequest request) {
        String clanId = demographicsAuthorization.requireAuthenticatedTenant();
        clanRepository.findByIdForUpdate(clanId).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy dòng họ"));
        Member member = memberRepository.findByBranch_ClanIdAndMemberId(clanId, memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên"));
        demographicsAuthorization.requireBranchScope(clanId, member.getBranch().getBranchId());
        if (!accountAccess.updateMemberContact(clanId, memberId, request.phoneNumber(), request.email())) {
            member.setPhoneNumber(request.phoneNumber()); member.setEmail(request.email());
            memberRepository.saveAndFlush(member);
        }
        return toFilteredResponses(List.of(member), clanId).getFirst();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MemberResponse updateDemographics(String memberId, UpdateMemberDemographicsRequest request) {
        String clanId = demographicsAuthorization.requireAuthenticatedTenant();
        // Same lock order as create/import: clan first, then read/check/write the member.
        clanRepository.findByIdForUpdate(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy dòng họ"));
        Member member = memberRepository.findByBranch_ClanIdAndMemberId(clanId, memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên"));
        FamilyBranch branch = member.getBranch();
        String branchId = branch.getBranchId();
        demographicsAuthorization.requireBranchScope(clanId, branchId);
        int minGeneration = resolveMinimumGeneration(branch, memberId);
        if (request.generation() < minGeneration) {
            throw new InvalidGenerationException(
                    "Đời thành viên (" + request.generation() + ") phải lớn hơn hoặc bằng Đời " + minGeneration
                            + " của nhánh");
        }
        if (request.dateOfBirth() != null && member.getDeathDate() != null
                && request.dateOfBirth().isAfter(member.getDeathDate())) {
            throw new BadRequestException("Ngày sinh không được sau ngày mất");
        }
        String name = request.fullName().trim();
        if (memberRepository.existsDuplicateDemographics(clanId, memberId, name,
                request.gender(), request.generation(), request.dateOfBirth())) {
            throw new DuplicateResourceException("Thông tin nhân khẩu trùng với thành viên khác");
        }
        if (request.parentMemberIdProvided()) {
            String resolvedParentId = resolveAndValidateParentMemberId(
                    clanId, memberId, request.parentMemberId(), request.generation());
            if (memberRepository.updateDemographicsWithParent(clanId, memberId, branchId, name,
                    request.dateOfBirth(), request.gender(), request.generation(), resolvedParentId) != 1) {
                throw new DuplicateResourceException("Thông tin thành viên đã thay đổi, vui lòng tải lại");
            }
        } else {
            if (member.getParentMemberId() != null) {
                resolveAndValidateParentMemberId(clanId, memberId, member.getParentMemberId(), request.generation());
            }
            if (memberRepository.updateDemographics(clanId, memberId, branchId, name,
                    request.dateOfBirth(), request.gender(), request.generation()) != 1) {
                throw new DuplicateResourceException("Thông tin thành viên đã thay đổi, vui lòng tải lại");
            }
        }
        Member updated = memberRepository.findByBranch_ClanIdAndMemberId(clanId, memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên"));
        return toFilteredResponses(List.of(updated), clanId).getFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public MemberResponse getMember(String memberId) {
        String clanId = TenantContext.getClanId();
        Member member = memberRepository.findByBranch_ClanIdAndMemberId(clanId, memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên"));
        return toFilteredResponses(List.of(member), clanId).getFirst();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MemberResponse createMember(String rawBranchId, CreateMemberRequest request) {
        String clanId = TenantContext.getClanId();
        String branchId = normalizeBranchId(rawBranchId);
        String fullName = request.fullName().trim();

        // 0. Serialize member creation per clan (SELECT ... FOR UPDATE on clans) so the duplicate
        //    check below cannot race with a concurrent insert of the same profile.
        clanRepository.findByIdForUpdate(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Clan not found with ID: " + clanId));

        // 1. Branch must exist inside the current clan (FK members.branch_id -> family_branches)
        FamilyBranch branch = branchRepository.findByClanIdAndBranchId(clanId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found with ID: " + branchId + " in clan: " + clanId));

        // 2. Role scope: CLAN_HEAD/ADMIN -> any branch; BRANCH_HEAD -> only the branch they represent
        authorizeBranchScope(clanId, branchId);

        // 3. A descendant added under an existing branch with a representative starts at branchLevel + 1
        int minGeneration = resolveMinimumGeneration(branch, null);
        if (request.generation() < minGeneration) {
            throw new InvalidGenerationException(
                    "Generation level mismatch: Member generation (" + request.generation() +
                            ") must be at least Đời " + minGeneration + " for branch " + branch.getBranchName()
            );
        }

        // 3.5 Validate optional direct parent link inside this clan
        String parentMemberId = resolveAndValidateParentMemberId(
                clanId, null, request.parentMemberId(), request.generation());

        // 4. Duplicate profile guard within the clan
        if (isDuplicateProfile(clanId, fullName, request.gender(), request.generation(), request.dateOfBirth())) {
            throw new DuplicateResourceException(
                    "A member profile with the same full name, gender, generation and date of birth already exists in clan: " + clanId
            );
        }

        String deathDateLunar = request.deathDateLunar() != null && !request.deathDateLunar().trim().isEmpty()
                ? request.deathDateLunar().trim() : null;

        // 5. Profiles created by managers are placeholders until a user account claims them (US-18)
        Member member = Member.builder()
                .memberId(generateUniqueMemberId())
                .fullName(fullName)
                .dateOfBirth(request.dateOfBirth())
                .gender(request.gender())
                .generation(request.generation())
                .status(request.status() != null ? request.status() : Member.STATUS_LIVING)
                .deathDateLunar(deathDateLunar)
                .branch(branch)
                .parentMemberId(parentMemberId)
                .isPlaceholder(true)
                .phoneNumber(request.phoneNumber()).email(request.email())
                .build();

        // saveAndFlush surfaces PK/FK/CHECK violations inside this transaction instead of at commit
        Member saved = memberRepository.saveAndFlush(member);
        log.info("Created placeholder member: clan={}, branch={}, memberId={}", clanId, branchId, saved.getMemberId());
        MemberResponse raw = memberMapper.toResponse(saved);
        PrivacyEvaluationContext ctx = buildPrivacyContext(clanId);
        return memberPrivacyPolicy.applyPrivacy(raw, null, ctx);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MemberResponse> getMembersByBranch(String rawBranchId) {
        String clanId = TenantContext.getClanId();
        String branchId = normalizeBranchId(rawBranchId);
        if (!branchRepository.existsByClanIdAndBranchId(clanId, branchId)) {
            throw new ResourceNotFoundException("Branch not found with ID: " + branchId + " in clan: " + clanId);
        }
        List<Member> members = memberRepository.findByBranch_ClanIdAndBranch_BranchId(clanId, branchId);
        return toFilteredResponses(members, clanId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MemberResponse> getMembersByClan() {
        String clanId = TenantContext.getClanId();
        List<Member> members = memberRepository.findByBranch_ClanId(clanId);
        return toFilteredResponses(members, clanId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MemberResponse> searchMembers(MemberSearchCriteria criteria) {
        String clanId = TenantContext.getClanId();
        MemberSearchCriteria clean = criteria != null ? criteria : MemberSearchCriteria.of(null, null, null, null, null, null);

        List<Member> members = memberRepository.searchMembers(
                clanId,
                clean.keyword(),
                clean.memberId(),
                clean.fullName(),
                clean.generation(),
                clean.branchId(),
                clean.status()
        );
        return toFilteredResponses(members, clanId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @com.familyfund.core.audit.annotation.Audited(
            action = com.familyfund.core.audit.model.AuditAction.STATUS_CHANGE,
            entityType = com.familyfund.core.audit.model.AuditEntityType.MEMBER,
            entityId = "#rawMemberId",
            description = "Cập nhật tình trạng sống/đã mất và ngày giỗ âm lịch thành viên")
    public MemberResponse updateLifeStatus(String rawMemberId, UpdateLifeStatusRequest request) {
        String clanId = TenantContext.getClanId();
        currentUserProvider.currentJwtPrincipal().ifPresent(principal -> {
            if (!java.util.Objects.equals(clanId, principal.clanId())) {
                throw new AccessDeniedException("Không có quyền cập nhật thành viên ngoài dòng họ đăng nhập");
            }
        });
        if (request == null || !("Living".equalsIgnoreCase(request.status()) || "Deceased".equalsIgnoreCase(request.status()))) {
            throw new BadRequestException("Trạng thái thành viên phải là Living hoặc Deceased");
        }
        String memberId = rawMemberId != null ? rawMemberId.trim() : "";
        if (memberId.isEmpty()) {
            throw new BadRequestException("Member ID must not be blank");
        }

        // Serialize with existing demographic/import writes before validating dates.
        clanRepository.findByIdForUpdate(clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy dòng họ"));
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + memberId));

        if (!clanId.equals(member.getBranch().getClanId())) {
            throw new ResourceNotFoundException("Member not found with ID: " + memberId + " in clan: " + clanId);
        }

        // Kiểm tra phạm vi quyền hạn (Dual-RBAC & Branch Scoping)
        authorizeBranchScope(clanId, member.getBranch().getBranchId());

        if (request.isDeceased()) {
            LocalDate deathDate = request.deathDate();
            if (deathDate == null) {
                throw new BadRequestException("Ngày mất là bắt buộc khi cập nhật thành viên sang trạng thái 'Đã mất' (Deceased)");
            }
            if (deathDate.isAfter(LocalDate.now())) {
                throw new BadRequestException("Ngày mất không được nằm trong tương lai");
            }
            if (member.getDateOfBirth() != null && deathDate.isBefore(member.getDateOfBirth())) {
                throw new BadRequestException("Ngày mất (" + deathDate + ") không được diễn ra trước ngày sinh (" + member.getDateOfBirth() + ")");
            }

            // Tự động tính ngày giỗ âm lịch chuẩn Việt Nam
            VietnameseLunarDate lunar = lunarCalendarConverter.convertSolarToLunar(deathDate);
            member.setStatus(Member.STATUS_DECEASED);
            member.setDeathDate(deathDate);
            member.setDeathDateLunar(lunar != null ? lunar.toShortAnniversaryString() : null);
            member.setBurialPlace(request.burialPlace() != null && !request.burialPlace().isBlank() ? request.burialPlace().trim() : null);
            log.info("Member {} marked as Deceased. Solar death date: {}, Lunar anniversary: {}",
                    memberId, deathDate, member.getDeathDateLunar());
        } else {
            // Chuyển về Living (hiệu đính)
            member.setStatus(Member.STATUS_LIVING);
            member.setDeathDate(null);
            member.setDeathDateLunar(null);
            member.setBurialPlace(null);
            log.info("Member {} life status reverted to Living", memberId);
        }

        Member saved = memberRepository.save(member);

        // Bắn Domain Event để module identity xử lý khóa/kích hoạt tài khoản
        eventPublisher.publishEvent(new MemberLifeStatusChangedEvent(
                saved.getMemberId(),
                clanId,
                saved.getStatus(),
                saved.getDeathDate(),
                saved.getDeathDateLunar()
        ));

        List<MemberResponse> responses = toFilteredResponses(List.of(saved), clanId);
        return responses.isEmpty() ? memberMapper.toResponse(saved) : responses.get(0);
    }

    private PrivacyEvaluationContext buildPrivacyContext(String clanId) {
        currentUserProvider.currentJwtPrincipal().ifPresent(principal -> {
            if (!java.util.Objects.equals(clanId, principal.clanId())) {
                throw new org.springframework.security.access.AccessDeniedException("Không có quyền xem hồ sơ ngoài dòng họ đăng nhập");
            }
        });
        String callerMemberId = currentUserProvider.currentMemberId().orElse(null);
        boolean isClanHead = currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD);

        Set<String> managedBranchIds = Collections.emptySet();
        if (callerMemberId != null && !isClanHead && currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)) {
            managedBranchIds = new HashSet<>(genealogyQueryService.getBranchIdsManagedByMember(clanId, callerMemberId));
        }

        return PrivacyEvaluationContext.builder()
                .callerMemberId(callerMemberId)
                .isClanHead(isClanHead)
                .managedBranchIds(managedBranchIds)
                .isAuthorizedOrganizer(false)
                .organizerContactMemberIds(callerMemberId == null ? Set.of() :
                        memberRepository.organizerContactMemberIds(clanId, callerMemberId))
                .build();
    }

    private List<MemberResponse> toFilteredResponses(List<Member> members, String clanId) {
        if (members == null || members.isEmpty()) {
            return Collections.emptyList();
        }

        PrivacyEvaluationContext ctx = buildPrivacyContext(clanId);

        List<String> memberIds = members.stream().map(Member::getMemberId).toList();
        Map<String, MemberPrivacySetting> settingsByMemberId = privacySettingRepository
                .findByMemberIdIn(memberIds)
                .stream()
                .collect(Collectors.toMap(MemberPrivacySetting::getMemberId, s -> s));

        Map<String, com.familyfund.core.security.AccountAccess.Contact> contacts = accountAccess.memberContacts(clanId, memberIds);
        return members.stream()
                .map(m -> {
                    MemberResponse raw = memberMapper.toResponse(m);
                    if (contacts.containsKey(m.getMemberId())) {
                        var contact = contacts.get(m.getMemberId());
                        raw = raw.toBuilder().phoneNumber(contact.phoneNumber()).email(contact.email()).build();
                    }
                    MemberPrivacySetting setting = settingsByMemberId.get(m.getMemberId());
                    return memberPrivacyPolicy.applyPrivacy(raw, setting, ctx);
                })
                .toList();
    }

    /**
     * The branch now comes from the request path (POST /api/v1/branches/{branchId}/members), so it must be
     * validated here instead of by Bean Validation on the body: it cannot be blank and must fit
     * `family_branches.branch_id VARCHAR(20)`.
     */
    private static String normalizeBranchId(String rawBranchId) {
        if (rawBranchId == null || rawBranchId.isBlank()) {
            throw new BadRequestException("Branch ID must not be blank");
        }
        String branchId = rawBranchId.trim();
        if (branchId.length() > BRANCH_ID_MAX_LENGTH) {
            throw new BadRequestException("Branch ID must not exceed " + BRANCH_ID_MAX_LENGTH + " characters");
        }
        return branchId;
    }

    private void authorizeBranchScope(String clanId, String branchId) {
        if (currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD) || currentUserProvider.hasAuthority(SystemRoles.ADMIN)) {
            return;
        }
        if (currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)) {
            String callerMemberId = currentUserProvider.currentMemberId()
                    .orElseThrow(() -> new AccessDeniedException("Branch head account is not linked to a member profile"));
            if (branchRepository.existsByClanIdAndBranchIdAndRepresentative_MemberId(clanId, branchId, callerMemberId)) {
                return;
            }
            throw new AccessDeniedException("Branch head may only add members to the branch they manage");
        }
        throw new AccessDeniedException("Insufficient role to add members");
    }

    private boolean isDuplicateProfile(String clanId, String fullName, String gender, Integer generation, LocalDate dateOfBirth) {
        if (dateOfBirth == null) {
            return memberRepository.existsByBranch_ClanIdAndFullNameIgnoreCaseAndGenderAndGenerationAndDateOfBirthIsNull(
                    clanId, fullName, gender, generation);
        }
        return memberRepository.existsByBranch_ClanIdAndFullNameIgnoreCaseAndGenderAndGenerationAndDateOfBirth(
                    clanId, fullName, gender, generation, dateOfBirth);
    }

    /**
     * Generates a member_id not yet present in `members`.
     * Layer 1: timestamp + CSPRNG suffix; Layer 2: existsByMemberId with bounded retries;
     * Layer 3: PRIMARY KEY constraint.
     */
    private static int resolveMinimumGeneration(FamilyBranch branch, String editingMemberId) {
        if (branch == null || branch.getGenerationLevel() == null) {
            return 1;
        }
        int branchLevel = branch.getGenerationLevel();
        if (branch.getRepresentative() == null) {
            return branchLevel;
        }
        if (editingMemberId != null && editingMemberId.equals(branch.getRepresentative().getMemberId())) {
            return branchLevel;
        }
        return branchLevel + 1;
    }

    private String resolveAndValidateParentMemberId(
            String clanId,
            String selfMemberId,
            String rawParentId,
            Integer childGeneration
    ) {
        if (rawParentId == null || rawParentId.isBlank()) {
            return null;
        }
        String parentId = rawParentId.trim();
        if (parentId.length() > BRANCH_ID_MAX_LENGTH) {
            throw new BadRequestException("Mã cha/mẹ không được vượt quá " + BRANCH_ID_MAX_LENGTH + " ký tự");
        }
        if (selfMemberId != null && parentId.equals(selfMemberId)) {
            throw new BadRequestException("Thành viên không thể là cha/mẹ của chính mình");
        }
        Member parent = memberRepository.findByBranch_ClanIdAndMemberId(clanId, parentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy hồ sơ cha/mẹ trong dòng họ"));
        if (childGeneration == null || parent.getGeneration() == null
                || !childGeneration.equals(parent.getGeneration() + 1)) {
            int expected = parent.getGeneration() != null ? parent.getGeneration() + 1 : 1;
            throw new InvalidGenerationException(
                    "Đời của con (" + childGeneration + ") phải bằng Đời của cha/mẹ cộng thêm 1 (Đời " + expected + ")");
        }
        if (selfMemberId != null) {
            Set<String> visited = new HashSet<>();
            String cursorParentId = parent.getParentMemberId();
            int guard = 0;
            while (cursorParentId != null && !cursorParentId.isBlank() && guard++ < 32) {
                if (selfMemberId.equals(cursorParentId)) {
                    throw new BadRequestException("Liên kết cha/mẹ tạo vòng lặp phả hệ không hợp lệ");
                }
                if (!visited.add(cursorParentId)) {
                    break;
                }
                cursorParentId = memberRepository.findByBranch_ClanIdAndMemberId(clanId, cursorParentId)
                        .map(Member::getParentMemberId)
                        .orElse(null);
            }
        }
        return parent.getMemberId();
    }

    String generateUniqueMemberId() {
        for (int attempt = 0; attempt < MAX_MEMBER_ID_ATTEMPTS; attempt++) {
            String candidate = memberIdGenerator.generate();
            if (!memberRepository.existsByMemberId(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Unable to generate a unique member ID, please try again");
    }
}
