package com.familyfund.identity.internal.controller;

import com.familyfund.core.security.JwtTokenProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.InvitationCode;
import com.familyfund.identity.internal.entity.InviteType;
import com.familyfund.identity.internal.entity.SystemRole;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.InvitationCodeRepository;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class InvitationBranchHeadIntegrationTest {

    private static final String CLAN = "CLAN_BH_INV_IT";
    private static final String BH_ACCOUNT = "ACC_BH_INV_IT";
    private static final String BH_MEMBER = "MEM_BH_INV_IT";
    private static final String MEM_ACCOUNT = "ACC_MEM_INV_IT";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ClanRepository clanRepository;
    @Autowired
    private FamilyBranchRepository branchRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private InvitationCodeRepository invitationCodeRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        clanRepository.save(Clan.builder().clanId(CLAN).clanName("Dòng họ US-16").build());

        FamilyBranch root = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_INV_ROOT").clanId(CLAN).branchName("Chi Gốc").generationLevel(1).build());
        FamilyBranch chi1 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_INV_CHI1").clanId(CLAN).branchName("Chi 1").parentBranch(root).generationLevel(2).build());
        FamilyBranch chi2 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_INV_CHI2").clanId(CLAN).branchName("Chi 2").parentBranch(root).generationLevel(2).build());
        branchRepository.save(FamilyBranch.builder()
                .branchId("BR_INV_CHI2_SUB").clanId(CLAN).branchName("Phân Chi 2.1").parentBranch(chi2).generationLevel(3).build());

        Member bhMember = memberRepository.save(Member.builder()
                .memberId(BH_MEMBER).fullName("Trưởng Chi 2").gender("Male").generation(2).branch(chi2).build());
        chi2.setRepresentative(bhMember);
        branchRepository.saveAndFlush(chi2);

        Member plainMember = memberRepository.save(Member.builder()
                .memberId("MEM_PLAIN_INV").fullName("Thành Viên Chi 1").gender("Male").generation(3).branch(chi1).build());

        userAccountRepository.save(UserAccount.builder()
                .accountId("ACC_CLAN").phoneNumber("0999016000")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(BH_ACCOUNT).memberId(bhMember.getMemberId()).phoneNumber("0999016001")
                .roles(Set.of(
                        entityManager.getReference(SystemRole.class, SystemRoles.BRANCH_HEAD),
                        entityManager.getReference(SystemRole.class, SystemRoles.MEMBER)))
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(MEM_ACCOUNT).memberId(plainMember.getMemberId()).phoneNumber("0999016002")
                .roles(Set.of(entityManager.getReference(SystemRole.class, SystemRoles.MEMBER)))
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());

        invitationCodeRepository.save(InvitationCode.builder()
                .inviteCode("INV_CLAN_ALL").clanId(CLAN).inviteType(InviteType.GeneralClanInvite)
                .shareableUrl("http://localhost:3000/join?code=INV_CLAN_ALL")
                .targetBranchId(null).maxUses(20).usedCount(0)
                .expiresAt(Instant.now().plus(14, ChronoUnit.DAYS)).isActive(true)
                .createdByAccountId("ACC_CLAN").build());
        invitationCodeRepository.save(InvitationCode.builder()
                .inviteCode("INV_CHI1").clanId(CLAN).inviteType(InviteType.GeneralClanInvite)
                .shareableUrl("http://localhost:3000/join?code=INV_CHI1")
                .targetBranchId("BR_INV_CHI1").maxUses(20).usedCount(0)
                .expiresAt(Instant.now().plus(14, ChronoUnit.DAYS)).isActive(true)
                .createdByAccountId("ACC_CLAN").build());
        invitationCodeRepository.save(InvitationCode.builder()
                .inviteCode("INV_CHI2").clanId(CLAN).inviteType(InviteType.GeneralClanInvite)
                .shareableUrl("http://localhost:3000/join?code=INV_CHI2")
                .targetBranchId("BR_INV_CHI2").maxUses(20).usedCount(0)
                .expiresAt(Instant.now().plus(14, ChronoUnit.DAYS)).isActive(true)
                .createdByAccountId(BH_ACCOUNT).build());
        invitationCodeRepository.save(InvitationCode.builder()
                .inviteCode("INV_CHI2_SUB").clanId(CLAN).inviteType(InviteType.GeneralClanInvite)
                .shareableUrl("http://localhost:3000/join?code=INV_CHI2_SUB")
                .targetBranchId("BR_INV_CHI2_SUB").maxUses(10).usedCount(0)
                .expiresAt(Instant.now().plus(14, ChronoUnit.DAYS)).isActive(true)
                .createdByAccountId(BH_ACCOUNT).build());
        invitationCodeRepository.flush();
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private String bearer(String accountId, String memberId, String fullName, String... roles) {
        return "Bearer " + jwtTokenProvider.generateAccessToken(
                accountId, CLAN, memberId, fullName, Set.of(roles));
    }

    @Test
    @DisplayName("ROLE_BRANCH_HEAD can create, list, update, regenerate, deactivate general invites within managed subtree only")
    void branchHeadSubtreeScopingEndToEnd() throws Exception {
        String branchHeadBearer = bearer(BH_ACCOUNT, BH_MEMBER, "Trưởng Chi 2",
                SystemRoles.BRANCH_HEAD, SystemRoles.MEMBER);

        // 1. Create in managed subtree (own branch & descendant) -> 201 Created
        mockMvc.perform(post("/api/v1/invitations/general")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"targetBranchId": "BR_INV_CHI2_SUB", "maxUses": 15, "validityDays": 10}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.targetBranchId").value("BR_INV_CHI2_SUB"));

        // 2. Create clan-wide or foreign branch -> 403 Forbidden
        mockMvc.perform(post("/api/v1/invitations/general")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"maxUses": 15, "validityDays": 10}
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/invitations/general")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"targetBranchId": "BR_INV_CHI1", "maxUses": 15, "validityDays": 10}
                                """))
                .andExpect(status().isForbidden());

        // 3. List general & managed invites -> only subtree codes returned
        mockMvc.perform(get("/api/v1/invitations/general")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[*].targetBranchId",
                        containsInAnyOrder("BR_INV_CHI2", "BR_INV_CHI2_SUB", "BR_INV_CHI2_SUB")));

        mockMvc.perform(get("/api/v1/invitations/manage")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)));

        // 4. Extend, regenerate, deactivate within subtree -> 200/201; foreign/clan-wide -> 403
        mockMvc.perform(patch("/api/v1/invitations/INV_CHI2_SUB")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"maxUses": 25}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.maxUses").value(25));

        mockMvc.perform(patch("/api/v1/invitations/INV_CHI1")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"maxUses": 25}
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/invitations/INV_CHI2_SUB/regenerate")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"maxUses": 12, "validityDays": 20}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.targetBranchId").value("BR_INV_CHI2_SUB"));

        mockMvc.perform(patch("/api/v1/invitations/INV_CHI2/deactivate")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/invitations/INV_CLAN_ALL/deactivate")
                        .header(HttpHeaders.AUTHORIZATION, branchHeadBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isForbidden());

        // 5. Plain ROLE_MEMBER is denied on all management endpoints -> 403
        String memberBearer = bearer(MEM_ACCOUNT, "MEM_PLAIN_INV", "Thành Viên Chi 1", SystemRoles.MEMBER);
        mockMvc.perform(get("/api/v1/invitations/manage")
                        .header(HttpHeaders.AUTHORIZATION, memberBearer)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isForbidden());
    }
}
