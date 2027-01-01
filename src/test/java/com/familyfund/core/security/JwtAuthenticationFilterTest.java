package com.familyfund.core.security;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.tenant.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class JwtAuthenticationFilterTest {

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private SessionVersionVerifier sessionVersionVerifier;

    @Mock
    private ClanStatusVerifier clanStatusVerifier;

    @Mock
    private FilterChain filterChain;

    @InjectMocks
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
        lenient().when(sessionVersionVerifier.matches(anyString(), anyLong())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Test
    @DisplayName("Normal: Request without Authorization header should proceed without setting authentication")
    void doFilter_NoHeader_ProceedsWithoutAuth() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain).doFilter(request, response);
        verify(jwtTokenProvider, never()).validateToken(anyString());
    }

    @Test
    @DisplayName("Normal: Request with valid Bearer token should set SecurityContext with ROLE_CLAN_HEAD and sync TenantContext")
    void doFilter_ValidToken_SetsAuthenticationAndClanTenancy() throws ServletException, IOException {
        String token = "valid.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_001");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_001");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_CLAN_HEAD"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_TRAN");

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getName()).isEqualTo("ACC_001");
        assertThat(auth.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_CLAN_HEAD");

        assertThat(auth.getPrincipal()).isInstanceOf(JwtPrincipal.class);
        JwtPrincipal principal = (JwtPrincipal) auth.getPrincipal();
        assertThat(principal.getAccountId()).isEqualTo("ACC_001");
        assertThat(principal.getMemberId()).isEqualTo("MEM_001");
        assertThat(principal.clanId()).isEqualTo("CLAN_TRAN");

        // Verify transparent tenancy synchronization (Task #9)
        assertThat(TenantContext.getClanId()).isEqualTo("CLAN_TRAN");
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Normal: Request with valid Bearer token having multiple roles should map all GrantedAuthorities")
    void doFilter_ValidTokenWithMultipleRoles_SetsAllAuthorities() throws ServletException, IOException {
        String token = "valid.multirole.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_ADMIN");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_ADMIN");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_CLAN_HEAD", "ROLE_ADMIN", "ROLE_MEMBER"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_LE");

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_CLAN_HEAD", "ROLE_ADMIN", "ROLE_MEMBER");
        assertThat(TenantContext.getClanId()).isEqualTo("CLAN_LE");
    }

    @Test
    @DisplayName("Edge case: When TenantContext is 'CLAN_DEFAULT', valid token with clanId should overwrite it")
    void doFilter_ValidToken_OverwritesClanDefaultTenantContext() throws ServletException, IOException {
        TenantContext.setClanId("CLAN_DEFAULT");

        String token = "valid.clan.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_002");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_002");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_CLAN_HEAD"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_VU");

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(TenantContext.getClanId()).isEqualTo("CLAN_VU");
    }

    @Test
    @DisplayName("Security (#266): Conflicting explicit TenantContext (X-Clan-Id spoofing) must be rejected with 403 Forbidden")
    void doFilter_ValidToken_RejectsConflictingExplicitTenantContextWith403() throws ServletException, IOException {
        TenantContext.setClanId("CLAN_CUSTOM_TENANT");

        String token = "valid.clan.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_003");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_003");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_CLAN_HEAD"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_TRAN");

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(response.getStatus()).isEqualTo(MockHttpServletResponse.SC_FORBIDDEN);
        assertThat(response.getContentAsString()).contains("Tenant mismatch");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    @DisplayName("Normal: Matching explicit TenantContext equal to JWT clanId proceeds normally")
    void doFilter_ValidToken_AllowsMatchingExplicitTenantContext() throws ServletException, IOException {
        TenantContext.setClanId("CLAN_TRAN");

        String token = "valid.clan.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_003");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_003");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_CLAN_HEAD"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_TRAN");

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(TenantContext.getClanId()).isEqualTo("CLAN_TRAN");
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Edge case: Valid token with null or empty clanId should not update TenantContext")
    void doFilter_ValidTokenWithBlankClanId_DoesNotOverwriteTenantContext() throws ServletException, IOException {
        String token = "valid.token.noclan";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_GLOBAL_ADMIN");
        when(jwtTokenProvider.getMemberId(token)).thenReturn(null);
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_ADMIN"));
        when(jwtTokenProvider.getClanId(token)).thenReturn(null);

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(TenantContext.getClanId()).isEqualTo(TenantContext.DEFAULT_CLAN_ID);
    }

    @Test
    @DisplayName("Edge case: Non-Bearer Authorization header (e.g. Basic auth) should be ignored")
    void doFilter_NonBearerAuthHeader_Ignored() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic dXNlcjpwYXNzd29yZA==");
        MockHttpServletResponse response = new MockHttpServletResponse();

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtTokenProvider, never()).validateToken(anyString());
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Edge case: 'Bearer ' with empty or whitespace-only token should be ignored")
    void doFilter_BearerWithoutToken_Ignored() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer   ");
        MockHttpServletResponse response = new MockHttpServletResponse();

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtTokenProvider, never()).validateToken(anyString());
        verify(filterChain).doFilter(request, response);
    }

    @Test
    void doFilter_RevokedSession_DoesNotAuthenticate() throws ServletException, IOException {
        String token = "revoked.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_001");
        when(sessionVersionVerifier.matches("ACC_001", 0L)).thenReturn(false);

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Abnormal: Request with invalid Bearer token should not authenticate")
    void doFilter_InvalidToken_Ignored() throws ServletException, IOException {
        String token = "invalid.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(false);

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Abnormal: When jwtTokenProvider throws an exception, filter should handle gracefully and continue chain")
    void doFilter_TokenProviderThrowsException_HandledGracefully() throws ServletException, IOException {
        String token = "malformed.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenThrow(new IllegalArgumentException("JWT claims string is null or empty"));

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        // Security context remains unauthenticated, filter chain continues to next filter
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain).doFilter(request, response);
    }

    @Test
    void malformedClanRetainsBaselineAuthenticationButNeverTrustedTenant() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer synthetic-malformed-clan");
        when(jwtTokenProvider.validateToken("synthetic-malformed-clan")).thenReturn(true);
        when(jwtTokenProvider.getAccountId("synthetic-malformed-clan")).thenReturn("ACC_001");
        when(jwtTokenProvider.getMemberId("synthetic-malformed-clan")).thenReturn("MEM_001");
        when(jwtTokenProvider.getRoles("synthetic-malformed-clan")).thenReturn(Set.of("ROLE_CLAN_HEAD"));
        when(jwtTokenProvider.getClanId("synthetic-malformed-clan")).thenThrow(new IllegalArgumentException("synthetic malformed clan"));
        jwtAuthenticationFilter.doFilter(request, new MockHttpServletResponse(), filterChain);
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getName()).isEqualTo("ACC_001");
        assertThat(((JwtPrincipal) auth.getPrincipal()).clanId()).isNull();
        verify(filterChain).doFilter(org.mockito.ArgumentMatchers.eq(request), any(MockHttpServletResponse.class));
    }

    @Test
    @DisplayName("S4-06: Global ROLE_ADMIN can switch target clan with valid X-Clan-Id header")
    void doFilter_GlobalAdmin_ValidTargetClanHeader_SetsTenantContext() throws Exception {
        String token = "valid.global.admin";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        request.addHeader("X-Clan-Id", "CLAN_TARGET");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_GLOBAL_ADMIN");
        when(jwtTokenProvider.getMemberId(token)).thenReturn(null);
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_ADMIN"));
        when(jwtTokenProvider.getClanId(token)).thenReturn(null);

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(TenantContext.getClanId()).isEqualTo("CLAN_TARGET");
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("S4-06: Global ROLE_ADMIN with conflicting or malformed X-Clan-Id is rejected with 403")
    void doFilter_GlobalAdmin_ConflictingOrMalformedClanHeader_Returns403() throws Exception {
        String token = "valid.global.admin";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        request.addHeader("X-Clan-Id", "CLAN_A");
        request.addHeader("X-Clan-Id", "CLAN_B");
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_GLOBAL_ADMIN");
        when(jwtTokenProvider.getMemberId(token)).thenReturn(null);
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_ADMIN"));
        when(jwtTokenProvider.getClanId(token)).thenReturn(null);

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(response.getStatus()).isEqualTo(MockHttpServletResponse.SC_FORBIDDEN);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    @DisplayName("Suspended clan JWT is blocked with HTTP 403 and CLAN_SUSPENDED code")
    void doFilter_SuspendedClan_Returns403AndClearsContext() throws Exception {
        String token = "member.suspended.clan";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_MEM");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_001");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_MEMBER"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_SUSP");
        when(clanStatusVerifier.isSuspended("CLAN_SUSP")).thenReturn(true);

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(response.getStatus()).isEqualTo(MockHttpServletResponse.SC_FORBIDDEN);
        assertThat(response.getContentAsString()).contains("CLAN_SUSPENDED");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    @DisplayName("ROLE_ADMIN JWT proceeds even when clan is suspended")
    void doFilter_AdminWithSuspendedClan_Proceeds() throws Exception {
        String token = "admin.suspended.clan";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(jwtTokenProvider.validateToken(token)).thenReturn(true);
        when(jwtTokenProvider.getAccountId(token)).thenReturn("ACC_ADMIN");
        when(jwtTokenProvider.getMemberId(token)).thenReturn("MEM_ADMIN");
        when(jwtTokenProvider.getRoles(token)).thenReturn(Set.of("ROLE_ADMIN", "ROLE_MEMBER"));
        when(jwtTokenProvider.getClanId(token)).thenReturn("CLAN_SUSP");

        jwtAuthenticationFilter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        verify(filterChain).doFilter(request, response);
    }
}
