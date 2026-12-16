package com.familyfund.genealogy.internal.service;

import com.familyfund.core.exception.*;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.internal.dto.request.UpdateMemberDemographicsRequest;
import com.familyfund.genealogy.internal.entity.*;
import com.familyfund.genealogy.internal.mapper.MemberMapper;
import com.familyfund.genealogy.internal.repository.*;
import com.familyfund.genealogy.internal.security.*;
import com.familyfund.genealogy.internal.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@ExtendWith(MockitoExtension.class)
@org.junit.jupiter.api.Tag("unit")
class MemberDemographicsServiceTest {
    @Mock MemberRepository members;
    @Mock FamilyBranchRepository branches;
    @Mock ClanRepository clans;
    @Mock MemberDemographicsAuthorization authorization;
    MemberServiceImpl service;
    Member member;
    final UpdateMemberDemographicsRequest request = new UpdateMemberDemographicsRequest(" New Name ", null, "Other", 3);

    @BeforeEach void setup() {
        service = new MemberServiceImpl(org.mockito.Mockito.mock(com.familyfund.core.security.AccountAccess.class), members, branches, clans, mock(MemberMapper.class),
                mock(MemberIdGenerator.class), mock(CurrentUserProvider.class), mock(MemberPrivacySettingRepository.class),
                mock(MemberPrivacyPolicy.class), mock(GenealogyQueryService.class), mock(VietnameseLunarCalendarConverter.class),
                mock(ApplicationEventPublisher.class), authorization);
        member = Member.builder().memberId("M").fullName("Old Name").gender("Male").generation(2)
                .status("Deceased").deathDate(LocalDate.of(2020, 1, 1))
                .branch(FamilyBranch.builder().branchId("B").clanId("C").generationLevel(2).build()).build();
        when(authorization.requireAuthenticatedTenant()).thenReturn("C");
        when(clans.findByIdForUpdate("C")).thenReturn(Optional.of(Clan.builder().clanId("C").build()));
        when(members.findByBranch_ClanIdAndMemberId("C", "M")).thenReturn(Optional.of(member));
    }
    @Test void updatesOnlyAllowlistedColumnsAfterClanLockAndScopeCheck() {
        when(members.updateDemographics("C", "M", "B", "New Name", null, "Other", 3)).thenReturn(1);
        service.updateDemographics("M", request);
        InOrder order = inOrder(authorization, clans, members);
        order.verify(authorization).requireAuthenticatedTenant();
        order.verify(clans).findByIdForUpdate("C");
        order.verify(members).findByBranch_ClanIdAndMemberId("C", "M");
        order.verify(authorization).requireBranchScope("C", "B");
        order.verify(members).existsDuplicateDemographics("C", "M", "New Name", "Other", 3, null);
        order.verify(members).updateDemographics("C", "M", "B", "New Name", null, "Other", 3);
        verify(members, never()).save(any());
        verify(members, never()).saveAndFlush(any());
        assertEquals("Old Name", member.getFullName()); // No managed entity mutation/whole-row save.
        assertEquals("Deceased", member.getStatus());
        assertEquals("B", member.getBranch().getBranchId());
    }
    @Test void rejectsDuplicateExcludingSelfInRepositoryArguments() {
        when(members.existsDuplicateDemographics("C", "M", "New Name", "Other", 3, null)).thenReturn(true);
        assertThrows(DuplicateResourceException.class, () -> service.updateDemographics("M", request));
        verify(members, never()).updateDemographics(any(), any(), any(), any(), any(), any(), any());
    }
    @Test void rejectsGenerationBelowBranch() {
        assertThrows(InvalidGenerationException.class, () -> service.updateDemographics("M",
                new UpdateMemberDemographicsRequest("A", null, "Male", 1)));
    }
    @Test void rejectsBirthAfterExistingDeath() {
        assertThrows(BadRequestException.class, () -> service.updateDemographics("M",
                new UpdateMemberDemographicsRequest("A", LocalDate.of(2021, 1, 1), "Male", 3)));
    }
    @Test void foreignOrMissingMemberIsNotFound() {
        when(members.findByBranch_ClanIdAndMemberId("C", "M")).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.updateDemographics("M", request));
        verify(authorization, never()).requireBranchScope(any(), any());
    }
    @Test void concurrentBranchChangeIsConflict() {
        assertThrows(DuplicateResourceException.class, () -> service.updateDemographics("M", request));
    }
    @Test void rejectsSelfParentAndValidatesParentGenerationPlusOne() {
        assertThrows(BadRequestException.class, () -> service.updateDemographics("M",
                new UpdateMemberDemographicsRequest("New Name", null, "Male", 3, "M", true)));

        Member parent = Member.builder().memberId("P1").generation(2)
                .branch(member.getBranch()).build();
        when(members.findByBranch_ClanIdAndMemberId("C", "P1")).thenReturn(Optional.of(parent));
        assertThrows(InvalidGenerationException.class, () -> service.updateDemographics("M",
                new UpdateMemberDemographicsRequest("New Name", null, "Male", 4, "P1", true)));

        when(members.updateDemographicsWithParent("C", "M", "B", "New Name", null, "Male", 3, "P1")).thenReturn(1);
        service.updateDemographics("M", new UpdateMemberDemographicsRequest("New Name", null, "Male", 3, "P1", true));
        verify(members).updateDemographicsWithParent("C", "M", "B", "New Name", null, "Male", 3, "P1");
    }
}
