package com.familyfund.identity.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.InviteCodeException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.OnboardingBranchTreeNode;
import com.familyfund.identity.api.dto.CreateGeneralInviteRequest;
import com.familyfund.identity.api.dto.InviteCodeResponse;
import com.familyfund.identity.api.dto.UpdateInvitationRequest;
import com.familyfund.identity.internal.entity.InvitationCode;
import com.familyfund.identity.internal.entity.InviteType;
import com.familyfund.identity.internal.repository.InvitationCodeRepository;
import com.familyfund.identity.internal.util.InviteCodeGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class InvitationServiceTest {

    private static final String TEST_CLAN_ID = "CLAN_01";
    private static final String OTHER_CLAN_ID = "CLAN_02";

    @Mock
    private InvitationCodeRepository invitationCodeRepository;

    @Mock
    private GenealogyQueryService genealogyQueryService;

    @Mock
    private InviteCodeGenerator inviteCodeGenerator;

    @Mock
    private com.familyfund.core.tenant.AuthenticatedTenantGuard tenantGuard;

    @Mock
    private CurrentUserProvider currentUserProvider;

    @InjectMocks
    private InvitationServiceImpl invitationService;

    private String testAccountId;

    @BeforeEach
    void setUp() {
        testAccountId = "ACC_ADMIN_01";
        TenantContext.setClanId(TEST_CLAN_ID);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("Create general invite with valid data and no target branch should assign clanId and succeed")
    void createGeneralClanInvite_WithoutBranch_ShouldSucceed() {
        CreateGeneralInviteRequest request = CreateGeneralInviteRequest.builder()
                .maxUses(50)
                .validityDays(7)
                .build();

        String generatedCode = "8K9P2X7N";
        String generatedUrl = "http://localhost:3000/join?code=8K9P2X7N";

        when(inviteCodeGenerator.generateCode()).thenReturn(generatedCode);
        when(invitationCodeRepository.existsByInviteCode(generatedCode)).thenReturn(false);
        when(inviteCodeGenerator.buildShareableUrl(generatedCode)).thenReturn(generatedUrl);
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(invocation -> invocation.getArgument(0));

        InviteCodeResponse response = invitationService.createGeneralClanInvite(request, testAccountId);

        assertNotNull(response);
        assertEquals(generatedCode, response.getInviteCode());
        assertEquals(TEST_CLAN_ID, response.getClanId());
        assertEquals(InviteType.GeneralClanInvite, response.getInviteType());
        assertEquals(generatedUrl, response.getShareableUrl());
        assertEquals(50, response.getMaxUses());
        assertEquals(0, response.getUsedCount());
        assertTrue(response.getIsActive());
        assertNull(response.getTargetBranchId());
        assertNull(response.getTargetMemberId());
        assertEquals(testAccountId, response.getCreatedByAccountId());

        ArgumentCaptor<InvitationCode> captor = ArgumentCaptor.forClass(InvitationCode.class);
        verify(invitationCodeRepository).save(captor.capture());
        InvitationCode savedEntity = captor.getValue();
        assertEquals(generatedCode, savedEntity.getInviteCode());
        assertEquals(TEST_CLAN_ID, savedEntity.getClanId());
        assertEquals(InviteType.GeneralClanInvite, savedEntity.getInviteType());
    }

    @Test
    @DisplayName("Create general invite with valid target branch should verify branch within current clanId and succeed")
    void createGeneralClanInvite_WithValidBranch_ShouldSucceed() {
        String branchId = "BRANCH_ROOT";
        CreateGeneralInviteRequest request = CreateGeneralInviteRequest.builder()
                .targetBranchId(branchId)
                .maxUses(100)
                .build();

        when(genealogyQueryService.existsBranch(TEST_CLAN_ID, branchId)).thenReturn(true);
        when(inviteCodeGenerator.generateCode()).thenReturn("GEN_CODE_1");
        when(invitationCodeRepository.existsByInviteCode("GEN_CODE_1")).thenReturn(false);
        when(inviteCodeGenerator.buildShareableUrl("GEN_CODE_1")).thenReturn("http://localhost:3000/join?code=GEN_CODE_1");
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(invocation -> invocation.getArgument(0));

        InviteCodeResponse response = invitationService.createGeneralClanInvite(request, testAccountId);

        assertNotNull(response);
        assertEquals(TEST_CLAN_ID, response.getClanId());
        assertEquals(branchId, response.getTargetBranchId());
        verify(genealogyQueryService).existsBranch(TEST_CLAN_ID, branchId);
    }

    @Test
    @DisplayName("Create general invite with branch belonging to another clan should fail tenant verification")
    void createGeneralClanInvite_BranchFromAnotherClan_ShouldThrowException() {
        String otherClanBranchId = "BRANCH_OTHER_CLAN";
        CreateGeneralInviteRequest request = CreateGeneralInviteRequest.builder()
                .targetBranchId(otherClanBranchId)
                .build();

        when(genealogyQueryService.existsBranch(TEST_CLAN_ID, otherClanBranchId)).thenReturn(false);

        assertThrows(ResourceNotFoundException.class,
                () -> invitationService.createGeneralClanInvite(request, testAccountId));

        verify(genealogyQueryService).existsBranch(TEST_CLAN_ID, otherClanBranchId);
        verify(invitationCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Create general invite with blank account ID should throw BadRequestException")
    void createGeneralClanInvite_BlankAccount_ShouldThrowBadRequest() {
        CreateGeneralInviteRequest request = CreateGeneralInviteRequest.builder().build();

        assertThrows(BadRequestException.class,
                () -> invitationService.createGeneralClanInvite(request, "   "));

        assertThrows(BadRequestException.class,
                () -> invitationService.createGeneralClanInvite(request, null));
    }

    @Test
    @DisplayName("Deactivate invite code scoped to current clan should succeed")
    void deactivateInviteCode_ExistingCodeInCurrentClan_ShouldSetIsActiveFalse() {
        String code = "INVITE_123";
        InvitationCode existingInvitation = InvitationCode.builder()
                .inviteCode(code)
                .clanId(TEST_CLAN_ID)
                .isActive(true)
                .build();

        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.of(existingInvitation));
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(invocation -> invocation.getArgument(0));

        invitationService.deactivateInviteCode(code, testAccountId);

        assertFalse(existingInvitation.getIsActive());
        verify(invitationCodeRepository).save(existingInvitation);
    }

    @Test
    @DisplayName("Deactivate invite code belonging to another clan should throw ResourceNotFoundException (prevent IDOR)")
    void deactivateInviteCode_CodeFromAnotherClan_ShouldThrowNotFound() {
        String code = "INVITE_OTHER_CLAN";
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> invitationService.deactivateInviteCode(code, testAccountId));

        verify(invitationCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Get active general invites should query repository strictly for current clan")
    void getActiveGeneralInvites_ShouldReturnListScopedToClan() {
        when(tenantGuard.requireClan("ROLE_CLAN_HEAD", "ROLE_BRANCH_HEAD", "ROLE_ADMIN")).thenReturn(TEST_CLAN_ID);
        InvitationCode code1 = InvitationCode.builder()
                .inviteCode("C1")
                .clanId(TEST_CLAN_ID)
                .inviteType(InviteType.GeneralClanInvite)
                .isActive(true)
                .build();

        InvitationCode code2 = InvitationCode.builder()
                .inviteCode("C2")
                .clanId(TEST_CLAN_ID)
                .inviteType(InviteType.GeneralClanInvite)
                .isActive(true)
                .build();

        when(invitationCodeRepository.findAllByClanIdAndInviteTypeAndIsActiveTrueOrderByCreatedAtDesc(TEST_CLAN_ID, InviteType.GeneralClanInvite))
                .thenReturn(List.of(code1, code2));

        List<InviteCodeResponse> results = invitationService.getActiveGeneralInvites();

        assertEquals(2, results.size());
        assertEquals("C1", results.get(0).getInviteCode());
        assertEquals(TEST_CLAN_ID, results.get(0).getClanId());
        assertEquals("C2", results.get(1).getInviteCode());
        assertEquals(TEST_CLAN_ID, results.get(1).getClanId());
    }

    @Test
    @DisplayName("Get invite by code should return details with clanId if valid, throw BadRequest if expired")
    void getInviteByCode_Validation() {
        String activeCode = "ACTIVE_CODE";
        InvitationCode activeEntity = InvitationCode.builder()
                .inviteCode(activeCode)
                .clanId(TEST_CLAN_ID)
                .isActive(true)
                .expiresAt(Instant.now().plus(5, ChronoUnit.DAYS))
                .build();

        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(activeCode)).thenReturn(Optional.of(activeEntity));
        InviteCodeResponse response = invitationService.getInviteByCode(activeCode);
        assertNotNull(response);
        assertEquals(activeCode, response.getInviteCode());
        assertEquals(TEST_CLAN_ID, response.getClanId());

        // Test expired code
        String expiredCode = "EXPIRED_CODE";
        InvitationCode expiredEntity = InvitationCode.builder()
                .inviteCode(expiredCode)
                .clanId(TEST_CLAN_ID)
                .isActive(true)
                .expiresAt(Instant.now().minus(1, ChronoUnit.DAYS))
                .build();

        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(expiredCode)).thenReturn(Optional.of(expiredEntity));
        assertThrows(BadRequestException.class, () -> invitationService.getInviteByCode(expiredCode));
    }

    @Test
    @DisplayName("Get invite by code when max uses exceeded should throw BadRequestException")
    void getInviteByCode_MaxUsesExceeded_ThrowsBadRequestException() {
        String code = "EXCEEDED_CODE";
        InvitationCode entity = InvitationCode.builder()
                .inviteCode(code)
                .clanId(TEST_CLAN_ID)
                .isActive(true)
                .maxUses(5)
                .usedCount(5)
                .expiresAt(Instant.now().plus(5, ChronoUnit.DAYS))
                .build();

        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.of(entity));

        BadRequestException ex = assertThrows(BadRequestException.class, () -> invitationService.getInviteByCode(code));
        assertTrue(ex.getMessage().contains("hết lượt sử dụng"));
    }

    @Test
    @DisplayName("Get invite by code should enrich clanName and targetBranchName from GenealogyQueryService")
    void getInviteByCode_EnrichWithClanAndBranchName() {
        String code = "ENRICHED_CODE";
        InvitationCode entity = InvitationCode.builder()
                .inviteCode(code)
                .clanId(TEST_CLAN_ID)
                .targetBranchId("BR_01")
                .isActive(true)
                .maxUses(10)
                .usedCount(2)
                .expiresAt(Instant.now().plus(5, ChronoUnit.DAYS))
                .build();

        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.of(entity));
        when(genealogyQueryService.getClanName(TEST_CLAN_ID)).thenReturn(Optional.of("Dòng họ Nguyễn"));
        when(genealogyQueryService.getBranchName(TEST_CLAN_ID, "BR_01")).thenReturn(Optional.of("Chi Trưởng"));

        InviteCodeResponse response = invitationService.getInviteByCode(code);
        assertNotNull(response);
        assertEquals("Dòng họ Nguyễn", response.getClanName());
        assertEquals("Chi Trưởng", response.getTargetBranchName());
    }

    @Test
    @DisplayName("Get onboarding branch tree should validate invite and delegate to GenealogyQueryService")
    void getOnboardingBranchTree_Success() {
        String code = "TREE_CODE";
        InvitationCode entity = InvitationCode.builder()
                .inviteCode(code)
                .clanId(TEST_CLAN_ID)
                .targetBranchId("BR_01")
                .isActive(true)
                .maxUses(10)
                .usedCount(1)
                .expiresAt(Instant.now().plus(5, ChronoUnit.DAYS))
                .build();

        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.of(entity));

        OnboardingBranchTreeNode mockTree = OnboardingBranchTreeNode.builder()
                .branchId("BR_01")
                .clanId(TEST_CLAN_ID)
                .branchName("Chi Trưởng")
                .build();
        when(genealogyQueryService.getOnboardingBranchTree(TEST_CLAN_ID, "BR_01")).thenReturn(mockTree);

        OnboardingBranchTreeNode result = invitationService.getOnboardingBranchTree(code);
        assertNotNull(result);
        assertEquals("BR_01", result.branchId());
        assertEquals("Chi Trưởng", result.branchName());
    }

    // ------------------------------------------------------------------ update / regenerate (mutating invitation_codes)

    @Test
    @DisplayName("Update invite applies expiry, max uses and activation flag present in the payload")
    void updateInviteCode_ShouldApplyOnlyPresentFields() {
        String code = "INV_UPD_01";
        InvitationCode existing = InvitationCode.builder()
                .inviteCode(code)
                .clanId(TEST_CLAN_ID)
                .inviteType(InviteType.GeneralClanInvite)
                .isActive(false)
                .maxUses(5)
                .usedCount(3)
                .expiresAt(Instant.now().minus(1, ChronoUnit.DAYS))
                .build();
        Instant newExpiry = Instant.now().plus(10, ChronoUnit.DAYS);

        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.of(existing));
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(inv -> inv.getArgument(0));

        InviteCodeResponse response = invitationService.updateInviteCode(code,
                UpdateInvitationRequest.builder().isActive(true).maxUses(9).expiresAt(newExpiry).build(),
                testAccountId);

        assertTrue(response.getIsActive());
        assertEquals(9, response.getMaxUses());
        assertEquals(newExpiry, response.getExpiresAt());
        verify(invitationCodeRepository).save(existing);
    }

    @Test
    @DisplayName("Update invite with validityDays recomputes the expiry from now")
    void updateInviteCode_ValidityDays_ShouldComputeRelativeExpiry() {
        String code = "INV_UPD_02";
        InvitationCode existing = InvitationCode.builder()
                .inviteCode(code).clanId(TEST_CLAN_ID).isActive(true).maxUses(5).usedCount(0)
                .build();
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.of(existing));
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(inv -> inv.getArgument(0));

        Instant before = Instant.now();
        InviteCodeResponse response = invitationService.updateInviteCode(code,
                UpdateInvitationRequest.builder().validityDays(3).build(), testAccountId);

        assertNotNull(response.getExpiresAt());
        assertTrue(response.getExpiresAt().isAfter(before.plus(2, ChronoUnit.DAYS)));
        assertTrue(response.getExpiresAt().isBefore(before.plus(4, ChronoUnit.DAYS)));
    }

    @Test
    @DisplayName("Update invite rejects a max uses lower than the counter already consumed")
    void updateInviteCode_MaxUsesBelowUsedCount_ShouldThrow() {
        String code = "INV_UPD_03";
        InvitationCode existing = InvitationCode.builder()
                .inviteCode(code).clanId(TEST_CLAN_ID).isActive(true).maxUses(10).usedCount(4)
                .build();
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.of(existing));

        BadRequestException ex = assertThrows(BadRequestException.class, () -> invitationService
                .updateInviteCode(code, UpdateInvitationRequest.builder().maxUses(2).build(), testAccountId));
        assertTrue(ex.getMessage().contains("không được nhỏ hơn số lượt đã dùng"));
        verify(invitationCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Update invite without any field is rejected")
    void updateInviteCode_EmptyPayload_ShouldThrow() {
        assertThrows(BadRequestException.class, () -> invitationService
                .updateInviteCode("INV_UPD_04", UpdateInvitationRequest.builder().build(), testAccountId));
    }

    @Test
    @DisplayName("Update invite cannot touch a code of another clan (IDOR guard)")
    void updateInviteCode_CodeFromAnotherClan_ShouldThrowNotFound() {
        String code = "INV_UPD_05";
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> invitationService
                .updateInviteCode(code, UpdateInvitationRequest.builder().maxUses(3).build(), testAccountId));
        verify(invitationCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Regenerate revokes the previous code and issues a new one with a reset counter")
    void regenerateInviteCode_ShouldReplaceOldCode() {
        String oldCode = "INV_OLD_01";
        InvitationCode existing = InvitationCode.builder()
                .inviteCode(oldCode)
                .clanId(TEST_CLAN_ID)
                .inviteType(InviteType.GeneralClanInvite)
                .targetBranchId("BR_01")
                .maxUses(20)
                .usedCount(7)
                .isActive(true)
                .expiresAt(Instant.now().plus(5, ChronoUnit.DAYS))
                .createdByAccountId("ACC_OLD")
                .build();

        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, oldCode)).thenReturn(Optional.of(existing));
        when(inviteCodeGenerator.generateCode()).thenReturn("NEWCODE1");
        when(invitationCodeRepository.existsByInviteCode("NEWCODE1")).thenReturn(false);
        when(inviteCodeGenerator.buildShareableUrl("NEWCODE1")).thenReturn("http://localhost:3000/join?code=NEWCODE1");
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(inv -> inv.getArgument(0));

        InviteCodeResponse response = invitationService.regenerateInviteCode(oldCode, null, testAccountId);

        assertFalse(existing.getIsActive(), "the replaced code must be revoked, not deleted");
        assertEquals("NEWCODE1", response.getInviteCode());
        assertEquals(0, response.getUsedCount());
        assertEquals(20, response.getMaxUses());
        assertEquals("BR_01", response.getTargetBranchId());
        assertEquals(TEST_CLAN_ID, response.getClanId());
        assertTrue(response.getIsActive());
    }

    @Test
    @DisplayName("Regenerate refuses position link codes because target_member_id is UNIQUE")
    void regenerateInviteCode_PositionLink_ShouldThrow() {
        String code = "POS_LINK_01";
        InvitationCode existing = InvitationCode.builder()
                .inviteCode(code).clanId(TEST_CLAN_ID).inviteType(InviteType.PositionLinkCode)
                .isActive(true).maxUses(1).usedCount(0).build();
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code)).thenReturn(Optional.of(existing));

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> invitationService.regenerateInviteCode(code, null, testAccountId));
        assertTrue(ex.getMessage().contains("Không thể tái tạo mã liên kết vị trí"));
        verify(invitationCodeRepository, never()).save(any());
    }

    // ------------------------------------------------------------------ machine-readable rejection reasons

    @Test
    @DisplayName("An expired code carries INVITE_CODE_EXPIRED")
    void getInviteByCode_Expired_CarriesErrorCode() {
        String code = "EXPIRED_CODE_2";
        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.of(InvitationCode.builder()
                .inviteCode(code).clanId(TEST_CLAN_ID).isActive(true).maxUses(10).usedCount(0)
                .expiresAt(Instant.now().minus(1, ChronoUnit.DAYS)).build()));

        InviteCodeException ex = assertThrows(InviteCodeException.class, () -> invitationService.getInviteByCode(code));
        assertEquals(InviteCodeException.EXPIRED, ex.getCode());
        assertTrue(ex.getMessage().contains("hết hạn sử dụng"));
    }

    @Test
    @DisplayName("An exhausted code carries INVITE_CODE_EXHAUSTED")
    void getInviteByCode_Exhausted_CarriesErrorCode() {
        String code = "EXHAUSTED_CODE_2";
        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.of(InvitationCode.builder()
                .inviteCode(code).clanId(TEST_CLAN_ID).isActive(true).maxUses(3).usedCount(3)
                .expiresAt(Instant.now().plus(1, ChronoUnit.DAYS)).build()));

        InviteCodeException ex = assertThrows(InviteCodeException.class, () -> invitationService.getInviteByCode(code));
        assertEquals(InviteCodeException.EXHAUSTED, ex.getCode());
        assertTrue(ex.getMessage().contains("hết lượt sử dụng"));
    }

    @Test
    @DisplayName("A revoked code carries INVITE_CODE_REVOKED instead of a plain not-found")
    void getInviteByCode_Revoked_CarriesErrorCode() {
        String code = "REVOKED_CODE_2";
        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.empty());
        when(invitationCodeRepository.findByInviteCode(code)).thenReturn(Optional.of(InvitationCode.builder()
                .inviteCode(code).clanId(TEST_CLAN_ID).isActive(false).build()));

        InviteCodeException ex = assertThrows(InviteCodeException.class, () -> invitationService.getInviteByCode(code));
        assertEquals(InviteCodeException.REVOKED, ex.getCode());
        assertTrue(ex.getMessage().contains("đã bị thu hồi"));
    }

    @Test
    @DisplayName("An unknown code still returns a 404 not-found")
    void getInviteByCode_Unknown_ThrowsNotFound() {
        String code = "MISSING_CODE";
        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code)).thenReturn(Optional.empty());
        when(invitationCodeRepository.findByInviteCode(code)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> invitationService.getInviteByCode(code));
    }

    @Test void listingDenialPrecedesRepositoryAccess() {
        org.mockito.Mockito.doThrow(new org.springframework.security.access.AccessDeniedException("denied"))
                .when(tenantGuard).requireClan("ROLE_CLAN_HEAD", "ROLE_BRANCH_HEAD", "ROLE_ADMIN");
        assertThrows(org.springframework.security.access.AccessDeniedException.class, invitationService::getActiveGeneralInvites);
        org.mockito.Mockito.verifyNoInteractions(invitationCodeRepository);
    }
    @Test void authorizedEmptyListingRemainsEmpty() {
        when(tenantGuard.requireClan("ROLE_CLAN_HEAD", "ROLE_BRANCH_HEAD", "ROLE_ADMIN")).thenReturn(TEST_CLAN_ID);
        when(invitationCodeRepository.findAllByClanIdAndInviteTypeAndIsActiveTrueOrderByCreatedAtDesc(TEST_CLAN_ID, InviteType.GeneralClanInvite)).thenReturn(List.of());
        assertTrue(invitationService.getActiveGeneralInvites().isEmpty());
    }

    @Test
    @DisplayName("getInviteByCode rejects PositionLinkCode for general onboarding")
    void getInviteByCode_PositionLinkCode_ShouldThrowBadRequest() {
        String code = "POS_ONLY_01";
        when(invitationCodeRepository.findByInviteCodeAndIsActiveTrue(code))
                .thenReturn(Optional.of(InvitationCode.builder()
                        .inviteCode(code)
                        .clanId(TEST_CLAN_ID)
                        .inviteType(InviteType.PositionLinkCode)
                        .isActive(true)
                        .expiresAt(Instant.now().plus(2, ChronoUnit.DAYS))
                        .build()));

        assertThrows(BadRequestException.class, () -> invitationService.getInviteByCode(code));
    }

    @Test
    @DisplayName("updateInviteCode rejects PositionLinkCode")
    void updateInviteCode_PositionLinkCode_ShouldThrowBadRequest() {
        String code = "POS_UPD_01";
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, code))
                .thenReturn(Optional.of(InvitationCode.builder()
                        .inviteCode(code)
                        .clanId(TEST_CLAN_ID)
                        .inviteType(InviteType.PositionLinkCode)
                        .isActive(true)
                        .maxUses(1)
                        .usedCount(0)
                        .build()));

        assertThrows(BadRequestException.class, () -> invitationService.updateInviteCode(
                code, UpdateInvitationRequest.builder().maxUses(5).build(), testAccountId));
        verify(invitationCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("regenerateInviteCode allows maxUses lower than old usedCount because counter resets to 0")
    void regenerateInviteCode_MaxUsesBelowOldUsedCount_ShouldSucceed() {
        String oldCode = "INV_OLD_20";
        InvitationCode existing = InvitationCode.builder()
                .inviteCode(oldCode)
                .clanId(TEST_CLAN_ID)
                .inviteType(InviteType.GeneralClanInvite)
                .targetBranchId("BR_01")
                .maxUses(50)
                .usedCount(20)
                .isActive(true)
                .expiresAt(Instant.now().plus(5, ChronoUnit.DAYS))
                .createdByAccountId("ACC_OLD")
                .build();

        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, oldCode)).thenReturn(Optional.of(existing));
        when(inviteCodeGenerator.generateCode()).thenReturn("NEWCODE5");
        when(invitationCodeRepository.existsByInviteCode("NEWCODE5")).thenReturn(false);
        when(inviteCodeGenerator.buildShareableUrl("NEWCODE5")).thenReturn("http://localhost:3000/join?code=NEWCODE5");
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(inv -> inv.getArgument(0));

        InviteCodeResponse response = invitationService.regenerateInviteCode(
                oldCode, UpdateInvitationRequest.builder().maxUses(5).build(), testAccountId);

        assertFalse(existing.getIsActive());
        assertEquals("NEWCODE5", response.getInviteCode());
        assertEquals(5, response.getMaxUses());
        assertEquals(0, response.getUsedCount());
    }

    @Test
    @DisplayName("ROLE_BRANCH_HEAD can create general invite for managed subtree branch and is denied for clan-wide or foreign branch")
    void branchHeadCreateGeneralInvite_EnforcesManagedSubtree() {
        when(currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)).thenReturn(true);
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_BH_1"));
        when(genealogyQueryService.getBranchIdsManagedByMember(TEST_CLAN_ID, "MEM_BH_1"))
                .thenReturn(List.of("BR_CHI_2", "BR_CHI_2_SUB"));

        // Clan-wide (null targetBranchId) -> AccessDeniedException
        assertThrows(AccessDeniedException.class, () -> invitationService.createGeneralClanInvite(
                CreateGeneralInviteRequest.builder().maxUses(10).validityDays(14).build(), "ACC_BH_1"));

        // Foreign branch -> AccessDeniedException
        when(genealogyQueryService.existsBranch(TEST_CLAN_ID, "BR_CHI_1")).thenReturn(true);
        assertThrows(AccessDeniedException.class, () -> invitationService.createGeneralClanInvite(
                CreateGeneralInviteRequest.builder().targetBranchId("BR_CHI_1").maxUses(10).validityDays(14).build(),
                "ACC_BH_1"));

        // Managed subtree branch -> succeeds
        when(genealogyQueryService.existsBranch(TEST_CLAN_ID, "BR_CHI_2_SUB")).thenReturn(true);
        when(inviteCodeGenerator.generateCode()).thenReturn("BH2SUB01");
        when(invitationCodeRepository.existsByInviteCode("BH2SUB01")).thenReturn(false);
        when(inviteCodeGenerator.buildShareableUrl("BH2SUB01")).thenReturn("http://localhost:3000/join?code=BH2SUB01");
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(inv -> inv.getArgument(0));

        InviteCodeResponse response = invitationService.createGeneralClanInvite(
                CreateGeneralInviteRequest.builder().targetBranchId("BR_CHI_2_SUB").maxUses(10).validityDays(14).build(),
                "ACC_BH_1");
        assertEquals("BH2SUB01", response.getInviteCode());
        assertEquals("BR_CHI_2_SUB", response.getTargetBranchId());
    }

    @Test
    @DisplayName("ROLE_BRANCH_HEAD listing and mutating invites are scoped to managed subtree only")
    void branchHeadManageInvites_FiltersAndGuardsSubtree() {
        when(currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)).thenReturn(true);
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("MEM_BH_1"));
        when(genealogyQueryService.getBranchIdsManagedByMember(TEST_CLAN_ID, "MEM_BH_1"))
                .thenReturn(List.of("BR_CHI_2", "BR_CHI_2_SUB"));
        when(tenantGuard.requireClan("ROLE_CLAN_HEAD", "ROLE_BRANCH_HEAD", "ROLE_ADMIN")).thenReturn(TEST_CLAN_ID);

        InvitationCode clanWide = InvitationCode.builder()
                .inviteCode("CLAN_ALL").clanId(TEST_CLAN_ID).inviteType(InviteType.GeneralClanInvite)
                .targetBranchId(null).isActive(true).maxUses(20).usedCount(0).build();
        InvitationCode foreign = InvitationCode.builder()
                .inviteCode("CHI1_CODE").clanId(TEST_CLAN_ID).inviteType(InviteType.GeneralClanInvite)
                .targetBranchId("BR_CHI_1").isActive(true).maxUses(20).usedCount(0).build();
        InvitationCode ownSub = InvitationCode.builder()
                .inviteCode("CHI2_SUB").clanId(TEST_CLAN_ID).inviteType(InviteType.GeneralClanInvite)
                .targetBranchId("BR_CHI_2_SUB").isActive(true).maxUses(20).usedCount(0)
                .expiresAt(Instant.now().plus(7, ChronoUnit.DAYS)).build();

        when(invitationCodeRepository.findAllByClanIdAndInviteTypeAndIsActiveTrueOrderByCreatedAtDesc(
                TEST_CLAN_ID, InviteType.GeneralClanInvite))
                .thenReturn(List.of(clanWide, foreign, ownSub));
        when(invitationCodeRepository.findAllByClanIdOrderByCreatedAtDesc(TEST_CLAN_ID))
                .thenReturn(List.of(clanWide, foreign, ownSub));

        assertEquals(List.of("CHI2_SUB"),
                invitationService.getActiveGeneralInvites().stream().map(InviteCodeResponse::getInviteCode).toList());
        assertEquals(List.of("CHI2_SUB"),
                invitationService.getManagedInvites().stream().map(InviteCodeResponse::getInviteCode).toList());

        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, "CHI1_CODE"))
                .thenReturn(Optional.of(foreign));
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, "CLAN_ALL"))
                .thenReturn(Optional.of(clanWide));
        when(invitationCodeRepository.findByClanIdAndInviteCode(TEST_CLAN_ID, "CHI2_SUB"))
                .thenReturn(Optional.of(ownSub));
        when(invitationCodeRepository.save(any(InvitationCode.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThrows(AccessDeniedException.class,
                () -> invitationService.deactivateInviteCode("CHI1_CODE", "ACC_BH_1"));
        assertThrows(AccessDeniedException.class,
                () -> invitationService.updateInviteCode("CLAN_ALL",
                        UpdateInvitationRequest.builder().maxUses(30).build(), "ACC_BH_1"));
        assertThrows(AccessDeniedException.class,
                () -> invitationService.regenerateInviteCode("CHI1_CODE", null, "ACC_BH_1"));

        InviteCodeResponse updated = invitationService.updateInviteCode(
                "CHI2_SUB", UpdateInvitationRequest.builder().maxUses(35).build(), "ACC_BH_1");
        assertEquals(35, updated.getMaxUses());
    }

}
