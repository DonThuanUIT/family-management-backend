package com.familyfund.genealogy.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.AccountAccess;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.internal.dto.request.UpdateRootBranchRequest;
import com.familyfund.genealogy.internal.dto.response.BranchDetailResponse;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.mapper.BranchMapper;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class GenealogyRootBranchTest {

    @Mock
    private FamilyBranchRepository branchRepository;

    @Mock
    private MemberRepository memberRepository;

    @Mock
    private ClanRepository clanRepository;

    @Mock
    private AccountAccess accountAccess;
    @Spy
    private com.familyfund.genealogy.internal.util.BranchIdGenerator branchIdGenerator = new com.familyfund.genealogy.internal.util.BranchIdGenerator();

    @Spy
    private BranchMapper branchMapper = Mappers.getMapper(BranchMapper.class);

    @InjectMocks
    private GenealogyServiceImpl genealogyService;

    private FamilyBranch mockRootBranch;
    private Clan mockClan;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        mockClan = Clan.builder()
                .clanId("CLAN_DEFAULT")
                .clanName("Default Clan")
                .build();

        mockRootBranch = FamilyBranch.builder()
                .branchId("BR_ROOT")
                .clanId("CLAN_DEFAULT")
                .branchName("Default Root Branch")
                .generationLevel(1)
                .parentBranch(null)
                .build();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("Update root branch successfully when root branch exists")
    void testUpdateRootBranch_Success_WhenRootExists() {
        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Dai Ton Branch")
                .description("First branch originating from Co Am village")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(branchRepository.save(any(FamilyBranch.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BranchDetailResponse response = genealogyService.updateRootBranch(request);

        assertNotNull(response);
        assertEquals("Default Clan", response.clanName());
        assertEquals("Dai Ton Branch", response.branchName());
        assertEquals(1, response.generationLevel());
        assertNull(response.parentBranchId());
        verify(branchRepository, times(1)).save(mockRootBranch);
    }

    @Test
    @DisplayName("Update root branch with explicit clanId via TenantContext")
    void testUpdateRootBranch_WithCustomClanId() {
        TenantContext.setClanId("CLAN_TRAN");
        try {
            UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                    .branchName("Root Branch Tran")
                    .build();

            Clan tranClan = Clan.builder()
                    .clanId("CLAN_TRAN")
                    .clanName("Tran Clan")
                    .build();

            FamilyBranch tranRoot = FamilyBranch.builder()
                    .branchId("BR_TRAN_ROOT")
                    .clanId("CLAN_TRAN")
                    .branchName("Root Branch Tran")
                    .generationLevel(1)
                    .parentBranch(null)
                    .build();

            when(clanRepository.findById("CLAN_TRAN")).thenReturn(Optional.of(tranClan));
            when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_TRAN")).thenReturn(Optional.of(tranRoot));
            when(branchRepository.save(any(FamilyBranch.class))).thenAnswer(invocation -> invocation.getArgument(0));

            BranchDetailResponse response = genealogyService.updateRootBranch(request);

            assertNotNull(response);
            assertEquals("CLAN_TRAN", response.clanId());
            assertEquals("Tran Clan", response.clanName());
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    @DisplayName("Update root branch throws ResourceNotFoundException when Clan does not exist")
    void testUpdateRootBranch_ClanNotFound_ThrowsException() {
        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Root Branch")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> genealogyService.updateRootBranch(request));
        verify(branchRepository, never()).save(any());
    }

    @Test
    @DisplayName("Update root branch successfully with representative/ancestor")
    void testUpdateRootBranch_Success_WithRepresentative() {
        Member mockRep = Member.builder()
                .memberId("MEM_001")
                .fullName("Grand Ancestor Nguyen Quy Cong")
                .generation(1)
                .gender("Male")
                .branch(mockRootBranch)
                .build();

        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Dai Ton Branch")
                .representativeId("MEM_001")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_001")).thenReturn(Optional.of(mockRep));
        when(accountAccess.hasActiveAccount("CLAN_DEFAULT", "MEM_001")).thenReturn(true);
        when(branchRepository.findByClanIdAndRepresentative_MemberId("CLAN_DEFAULT", "MEM_001")).thenReturn(List.of());
        when(branchRepository.save(any(FamilyBranch.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BranchDetailResponse response = genealogyService.updateRootBranch(request);

        assertNotNull(response);
        assertEquals("MEM_001", response.representativeId());
        assertEquals("Grand Ancestor Nguyen Quy Cong", response.representativeName());
        verify(memberRepository, times(1)).findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_001");
    }

    @Test
    @DisplayName("Throws ResourceNotFoundException when representative ID is not found")
    void testUpdateRootBranch_RepresentativeNotFound_ThrowsException() {
        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Dai Ton Branch")
                .representativeId("MEM_NON_EXIST")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_NON_EXIST")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> genealogyService.updateRootBranch(request));
        verify(branchRepository, never()).save(any());
    }

    @Test
    @DisplayName("Throws BusinessRuleException when representative already leads another branch")
    void testUpdateRootBranch_RepresentativeAlreadyLeadsOtherBranch_ThrowsException() {
        FamilyBranch chi2 = FamilyBranch.builder()
                .branchId("BR_CHI_2")
                .clanId("CLAN_DEFAULT")
                .branchName("Chi 2 - Nhánh Giáp")
                .generationLevel(2)
                .build();
        Member mockRep = Member.builder()
                .memberId("MEM_TRUONG_CHI")
                .fullName("Nguyễn Văn An")
                .generation(2)
                .gender("Male")
                .branch(chi2)
                .build();

        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Chi Gốc (Đại Tôn)")
                .representativeId("MEM_TRUONG_CHI")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_TRUONG_CHI")).thenReturn(Optional.of(mockRep));
        when(accountAccess.hasActiveAccount("CLAN_DEFAULT", "MEM_TRUONG_CHI")).thenReturn(true);
        when(branchRepository.findByClanIdAndRepresentative_MemberId("CLAN_DEFAULT", "MEM_TRUONG_CHI")).thenReturn(List.of(chi2));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> genealogyService.updateRootBranch(request));
        assertTrue(ex.getMessage().contains("Nguyễn Văn An"));
        assertTrue(ex.getMessage().contains("Chi 2 - Nhánh Giáp"));
        verify(branchRepository, never()).save(any());
    }

    @Test
    @DisplayName("Transfers representative atomically and assigns replacement to previous branch")
    void testUpdateRootBranch_TransferRepresentativeWithReplacement_UpdatesBothBranches() {
        FamilyBranch chi2 = FamilyBranch.builder()
                .branchId("BR_CHI_2")
                .clanId("CLAN_DEFAULT")
                .branchName("Chi 2 - Nhánh Giáp")
                .generationLevel(2)
                .build();
        Member repAn = Member.builder()
                .memberId("MEM_TRUONG_CHI")
                .fullName("Nguyễn Văn An")
                .generation(2)
                .gender("Male")
                .status(Member.STATUS_LIVING)
                .branch(chi2)
                .build();
        Member replacement = Member.builder()
                .memberId("MEM_MAI_ANH")
                .fullName("Nguyễn Thị Mai Anh")
                .generation(3)
                .gender("Female")
                .status(Member.STATUS_LIVING)
                .branch(chi2)
                .build();
        chi2.setRepresentative(repAn);

        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Chi Gốc (Đại Tôn)")
                .representativeId("MEM_TRUONG_CHI")
                .transferRepresentative(true)
                .previousBranchReplacementRepresentativeId("MEM_MAI_ANH")
                .build();

        Member oldClanHead = Member.builder()
                .memberId("MEM_TRUONG_TOC")
                .fullName("Nguyễn Trọng Hoàng")
                .generation(1)
                .gender("Male")
                .status(Member.STATUS_LIVING)
                .branch(mockRootBranch)
                .build();
        mockRootBranch.setRepresentative(oldClanHead);

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_TRUONG_CHI")).thenReturn(Optional.of(repAn));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_MAI_ANH")).thenReturn(Optional.of(replacement));
        when(accountAccess.hasActiveAccount("CLAN_DEFAULT", "MEM_TRUONG_CHI")).thenReturn(true);
        when(accountAccess.hasActiveAccount("CLAN_DEFAULT", "MEM_MAI_ANH")).thenReturn(true);
        when(branchRepository.findByClanIdAndRepresentative_MemberId("CLAN_DEFAULT", "MEM_TRUONG_CHI")).thenReturn(List.of(chi2));
        when(branchRepository.findByClanIdAndRepresentative_MemberId("CLAN_DEFAULT", "MEM_MAI_ANH")).thenReturn(List.of());
        when(branchRepository.save(any(FamilyBranch.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BranchDetailResponse response = genealogyService.updateRootBranch(request);

        assertEquals("MEM_TRUONG_CHI", response.representativeId());
        assertEquals(replacement, chi2.getRepresentative());
        assertEquals(mockRootBranch, repAn.getBranch());
        verify(memberRepository).save(repAn);
        verify(branchRepository).save(chi2);
        verify(branchRepository).save(mockRootBranch);
        verify(accountAccess).syncLeadershipRole("CLAN_DEFAULT", "MEM_TRUONG_CHI", "MEM_MAI_ANH", SystemRoles.BRANCH_HEAD);
        verify(accountAccess).syncLeadershipRole("CLAN_DEFAULT", "MEM_TRUONG_TOC", "MEM_TRUONG_CHI", SystemRoles.CLAN_HEAD);
    }

    @Test
    @DisplayName("Rejects assigning a placeholder/unactivated member as representative")
    void testUpdateRootBranch_UnactivatedMember_ThrowsException() {
        Member placeholder = Member.builder()
                .memberId("MEM_VIRTUAL")
                .fullName("Nguyễn Văn Ảo")
                .generation(2)
                .gender("Male")
                .status(Member.STATUS_LIVING)
                .isPlaceholder(true)
                .branch(mockRootBranch)
                .build();

        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Chi Gốc (Đại Tôn)")
                .representativeId("MEM_VIRTUAL")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_VIRTUAL")).thenReturn(Optional.of(placeholder));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> genealogyService.updateRootBranch(request));
        assertTrue(ex.getMessage().contains("kích hoạt"));
        verify(branchRepository, never()).save(any());
    }

    @Test
    @DisplayName("Rejects assigning a deceased member as representative")
    void testUpdateRootBranch_DeceasedRepresentative_ThrowsException() {
        Member deceased = Member.builder()
                .memberId("MEM_ANCESTOR")
                .fullName("Cụ Nguyễn Đức Minh")
                .generation(1)
                .gender("Male")
                .status(Member.STATUS_DECEASED)
                .branch(mockRootBranch)
                .build();

        UpdateRootBranchRequest request = UpdateRootBranchRequest.builder()
                .branchName("Chi Gốc (Đại Tôn)")
                .representativeId("MEM_ANCESTOR")
                .build();

        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));
        when(memberRepository.findByBranch_ClanIdAndMemberId("CLAN_DEFAULT", "MEM_ANCESTOR")).thenReturn(Optional.of(deceased));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> genealogyService.updateRootBranch(request));
        assertTrue(ex.getMessage().contains("đã mất"));
        verify(branchRepository, never()).save(any());
    }

    @Test
    @DisplayName("Get root branch successfully")
    void testGetRootBranch_Success() {
        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.of(mockRootBranch));

        BranchDetailResponse response = genealogyService.getRootBranch();

        assertNotNull(response);
        assertEquals("BR_ROOT", response.branchId());
        assertEquals("Default Clan", response.clanName());
        assertEquals(1, response.generationLevel());
    }

    @Test
    @DisplayName("Throws ResourceNotFoundException when Clan does not exist on getRootBranch")
    void testGetRootBranch_ClanNotFound_ThrowsException() {
        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> genealogyService.getRootBranch());
    }

    @Test
    @DisplayName("Throws ResourceNotFoundException when root branch does not exist")
    void testGetRootBranch_NotFound_ThrowsException() {
        when(clanRepository.findById("CLAN_DEFAULT")).thenReturn(Optional.of(mockClan));
        when(branchRepository.findFirstByClanIdAndParentBranchIsNullOrderByGenerationLevelAscBranchIdAsc("CLAN_DEFAULT")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> genealogyService.getRootBranch());
    }
}
