package com.familyfund.genealogy.internal.controller;

import com.familyfund.core.config.SecurityConfig;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.security.*;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.internal.security.MemberDemographicsAuthorization;
import com.familyfund.genealogy.internal.service.GenealogyService;
import com.familyfund.genealogy.internal.service.MemberService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Set;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/** Real production security chain and MVC validation; mocked persistence, no Boot/DB context. */
@SpringJUnitWebConfig(MemberDemographicsSecurityTest.Config.class)
@org.junit.jupiter.api.Tag("unit")
class MemberDemographicsSecurityTest {
    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtAuthenticationEntryPoint.class,
            CurrentUserProvider.class, MemberDemographicsAuthorization.class,
            MemberController.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean JwtTokenProvider tokens() {
            return new JwtTokenProvider("test-only-demographics-signing-key-with-64-characters-not-production", 60000, 120000);
        }
        @Bean SessionVersionVerifier sessions() { return (account, version) -> "A".equals(account) && version == 0; }
        @Bean GenealogyQueryService branches() { return mock(GenealogyQueryService.class); }
        @Bean MemberService members() { return mock(MemberService.class); }
        @Bean GenealogyService genealogy() { return mock(GenealogyService.class); }
    }

    @Autowired WebApplicationContext context;
    @Autowired JwtTokenProvider tokens;
    @Autowired MemberService members;
    @Autowired GenealogyQueryService branches;
    @Autowired MemberDemographicsAuthorization authorization;
    MockMvc mvc;
    static final String PATH = "/api/v1/members/M/demographics";
    static final String BODY = """
            {"fullName":"Test Member","dateOfBirth":null,"gender":"Other","generation":3}
            """;

    @BeforeEach void setup() {
        reset(members, branches);
        mvc = webAppContextSetup(context).addFilters(new TenantFilter()).apply(springSecurity()).build();
        when(members.updateDemographics(anyString(), any())).thenAnswer(invocation -> {
            String clan = authorization.requireAuthenticatedTenant();
            authorization.requireBranchScope(clan, "B");
            return null;
        });
    }

    String token(String clan, String member, String role) {
        return tokens.generateAccessToken("A", clan, member, "Test", Set.of("ROLE_" + role));
    }

    @Test void clanHeadAllowedThroughActualChain() throws Exception {
        mvc.perform(put(PATH).header("Authorization", "Bearer " + token("C", "M", "CLAN_HEAD"))
                .contentType("application/json").content(BODY)).andExpect(status().isOk());
    }
    @Test void managedBranchAllowedById() throws Exception {
        when(branches.isBranchInManagedSubtree("C", "HEAD", "B")).thenReturn(true);
        mvc.perform(put(PATH).header("Authorization", "Bearer " + token("C", "HEAD", "BRANCH_HEAD"))
                .contentType("application/json").content(BODY)).andExpect(status().isOk());
    }
    @Test void standaloneAdminMustExplicitlySelectOneExistingClan() throws Exception {
        String bearer = "Bearer " + token(null, null, "ADMIN");
        when(branches.getClanName("C")).thenReturn(java.util.Optional.of("Synthetic"));
        mvc.perform(put(PATH).header("Authorization", bearer).header("X-Clan-Id", "C")
                .contentType("application/json").content(BODY)).andExpect(status().isOk());
        mvc.perform(put(PATH).header("Authorization", bearer).param("clanId", "C")
                .contentType("application/json").content(BODY)).andExpect(status().isOk());
        mvc.perform(put(PATH).header("Authorization", bearer)
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        mvc.perform(put(PATH).header("Authorization", bearer).header("X-Clan-Id", "OTHER").param("clanId", "C")
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        mvc.perform(put(PATH).header("Authorization", bearer).param("clanId", "C", "OTHER")
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
    }

    @Test void scopedAdminRemainsBoundToSignedClan() throws Exception {
        String bearer = "Bearer " + token("C", "OTHER", "ADMIN");
        mvc.perform(put(PATH).header("Authorization", bearer)
                .contentType("application/json").content(BODY)).andExpect(status().isOk());
        mvc.perform(put(PATH).header("Authorization", bearer).header("X-Clan-Id", "OTHER")
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
    }

    @ParameterizedTest @ValueSource(strings = {"MEMBER", "BRANCH_HEAD"})
    void rejectsUnauthorizedRolesAndUnmanagedBranch(String role) throws Exception {
        mvc.perform(put(PATH).header("Authorization", "Bearer " + token("C", "OTHER", role))
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
    }
    @Test void rejectsMissingIdentityAndTenant() throws Exception {
        for (String jwt : new String[]{token(null, "M", "CLAN_HEAD"), token("C", null, "BRANCH_HEAD")}) {
            mvc.perform(put(PATH).header("Authorization", "Bearer " + jwt)
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        }
    }
    @Test void rejectsBothTenantHintsIndependently() throws Exception {
        String bearer = "Bearer " + token("C", "M", "CLAN_HEAD");
        mvc.perform(put(PATH).header("Authorization", bearer).header("X-Clan-Id", "FOREIGN")
                .param("clanId", "C").contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        mvc.perform(put(PATH).header("Authorization", bearer).param("clanId", "FOREIGN")
                .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
    }
    @Test void rejectsUnauthenticatedAndRefreshToken() throws Exception {
        mvc.perform(put(PATH).contentType("application/json").content(BODY)).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH).header("Authorization", "Bearer " + tokens.generateRefreshToken("A"))
                .contentType("application/json").content(BODY)).andExpect(status().isUnauthorized());
    }
    @ParameterizedTest @ValueSource(strings = {
            "{}", "[]", "null",
            "{\"fullName\":\"A\",\"gender\":\"Male\",\"generation\":1}",
            "{\"fullName\":\"A\",\"dateOfBirth\":null,\"gender\":\"Male\",\"generation\":\"1\"}",
            "{\"fullName\":\"A\",\"dateOfBirth\":null,\"gender\":\"Male\",\"generation\":1.5}",
            "{\"fullName\":\"A\",\"dateOfBirth\":null,\"gender\":\"Male\",\"generation\":1,\"branchId\":\"X\"}",
            "{\"fullName\":\" \",\"dateOfBirth\":null,\"gender\":\"Other\",\"generation\":1}",
            "{\"fullName\":\"A\",\"dateOfBirth\":\"2025-02-30\",\"gender\":\"Other\",\"generation\":1}",
            "{\"fullName\":\"A\",\"dateOfBirth\":null,\"gender\":\"other\",\"generation\":0}"
    })
    void strictContract(String body) throws Exception {
        mvc.perform(put(PATH).header("Authorization", "Bearer " + token("C", "M", "CLAN_HEAD"))
                .contentType("application/json").content(body)).andExpect(status().isBadRequest());
        verify(members, never()).updateDemographics(anyString(), any());
    }
}
