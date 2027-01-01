package com.familyfund.core.tenant;
import com.familyfund.core.security.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
@Tag("unit")
class AuthenticatedTenantGuardTest {
    AccountAccess source = mock(AccountAccess.class);
    AuthenticatedTenantGuard guard = new AuthenticatedTenantGuard(new CurrentUserProvider(), source);
    void auth(Object identity, String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(identity,null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList()));
    }
    @BeforeEach void init() {
        TenantContext.setClanId("CLAN_A");
        auth(new JwtPrincipal("ACCOUNT", "MEMBER", "CLAN_A"), "ROLE_CLAN_HEAD", "ROLE_MEMBER");
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); TenantContext.clear(); }
    AccountAccess.Snapshot snapshot(String account, String member, String clan, String... roles) {
        return new AccountAccess.Snapshot(account,member,clan,Set.of(roles));
    }
    @ParameterizedTest @ValueSource(strings={"ROLE_MEMBER","ROLE_CLAN_HEAD","ROLE_BRANCH_HEAD"})
    void reportRequiresExplicitVerifiedSeededMembership(String role) {
        String clan = TenantContext.DEFAULT_CLAN_ID;
        auth(new JwtPrincipal("ACCOUNT","MEMBER",clan), role);
        TenantContext.clear();
        assertThatThrownBy(guard::requireEventReportClan).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(source);
        TenantContext.setClanId(clan);
        when(source.current()).thenReturn(snapshot("ACCOUNT","MEMBER",clan,role))
                .thenReturn(snapshot("ACCOUNT","MEMBER","OTHER",role));
        assertThat(guard.requireEventReportClan()).isEqualTo(clan);
        assertThatThrownBy(guard::requireEventReportClan).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> guard.requireClan(role)).isInstanceOf(AccessDeniedException.class);
    }

    @Test void everyInvocationReadsCurrentIdentity() {
        when(source.current()).thenReturn(snapshot("ACCOUNT","MEMBER","CLAN_A","ROLE_CLAN_HEAD"))
                .thenReturn(snapshot("ACCOUNT","MEMBER","CLAN_A","ROLE_MEMBER"));
        assertThat(guard.requireClan("ROLE_CLAN_HEAD")).isEqualTo("CLAN_A");
        assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);
        verify(source,times(2)).current();
    }
    @ParameterizedTest @ValueSource(strings={"account","member","clan","role","null"})
    void inconsistentLiveIdentityDenies(String changed) {
        when(source.current()).thenReturn(changed.equals("null")?null:snapshot(
                changed.equals("account")?"OTHER":"ACCOUNT",changed.equals("member")?"OTHER":"MEMBER",
                changed.equals("clan")?"OTHER":"CLAN_A",changed.equals("role")?"ROLE_ADMIN":"ROLE_CLAN_HEAD"));
        assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);
    }
    @Test void legacyCannotAcquireTrustFromContext() {
        auth(new JwtPrincipal("ACCOUNT","MEMBER"),"ROLE_CLAN_HEAD");
        assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(source);
    }
    @Test void malformedAndDefaultClaimsDenyBeforeIdentityRead() {
        for (String clan : new String[]{null,""," CLAN_A","CLAN_DEFAULT","bad/clan"}) {
            auth(new JwtPrincipal("ACCOUNT","MEMBER",clan),"ROLE_CLAN_HEAD");
            assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);
        }
        verifyNoInteractions(source);
    }
    @Test void scopedAdminCannotSelectAnotherClan() {
        auth(new JwtPrincipal("ACCOUNT","MEMBER","CLAN_A"),"ROLE_ADMIN");
        when(source.current()).thenReturn(snapshot("ACCOUNT","MEMBER","CLAN_A","ROLE_ADMIN"));
        TenantContext.setClanId("CLAN_B");
        assertThatThrownBy(() -> guard.requireClan("ROLE_ADMIN")).isInstanceOf(AccessDeniedException.class);
    }
    @Test void liveAssignmentCannotElevateOldToken() {
        auth(new JwtPrincipal("ACCOUNT","MEMBER","CLAN_A"),"ROLE_MEMBER");
        when(source.current()).thenReturn(snapshot("ACCOUNT","MEMBER","CLAN_A","ROLE_CLAN_HEAD"));
        assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);
    }
    @Test void oneRemainingRoleMustAlsoBeInTokenAndAllowlist() {
        when(source.current()).thenReturn(snapshot("ACCOUNT","MEMBER","CLAN_A","ROLE_MEMBER"));
        assertThat(guard.requireClan("ROLE_CLAN_HEAD","ROLE_MEMBER")).isEqualTo("CLAN_A");
    }
    @Test void sourceFailureCannotAuthorizeOrExposeInternalMessage() {
        when(source.current()).thenThrow(new IllegalStateException("synthetic-internal-detail"));
        assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD"))
                .isExactlyInstanceOf(RuntimeException.class).hasMessage("Tenant authorization source unavailable");
    }

    @Test void incompleteLiveBindingsDeny() {
        for (AccountAccess.Snapshot snapshot : java.util.List.of(
            snapshot(null,"MEMBER","CLAN_A","ROLE_CLAN_HEAD"),
            snapshot("ACCOUNT",null,"CLAN_A","ROLE_CLAN_HEAD"),
            snapshot("ACCOUNT","MEMBER",null,"ROLE_CLAN_HEAD"))) {
            when(source.current()).thenReturn(snapshot);
            assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test void globalAdminRequiresExplicitNonDefaultTargetClanAndLiveVerification() {
        auth(new JwtPrincipal("ACC_GLOBAL", null, null), "ROLE_ADMIN");
        when(source.currentAccount()).thenReturn(new AccountAccess.Snapshot("ACC_GLOBAL", null, null, Set.of("ROLE_ADMIN")));

        TenantContext.setClanId("CLAN_B");
        assertThat(guard.requireClan("ROLE_CLAN_HEAD", "ROLE_ADMIN")).isEqualTo("CLAN_B");

        // Allowlist without ROLE_ADMIN denied
        assertThatThrownBy(() -> guard.requireClan("ROLE_CLAN_HEAD")).isInstanceOf(AccessDeniedException.class);

        // Default clan denied
        TenantContext.setClanId(TenantContext.DEFAULT_CLAN_ID);
        assertThatThrownBy(() -> guard.requireClan("ROLE_ADMIN")).isInstanceOf(AccessDeniedException.class);

        // Revoked live admin denied
        TenantContext.setClanId("CLAN_B");
        when(source.currentAccount()).thenReturn(new AccountAccess.Snapshot("ACC_GLOBAL", null, null, Set.of("ROLE_MEMBER")));
        assertThatThrownBy(() -> guard.requireClan("ROLE_ADMIN")).isInstanceOf(AccessDeniedException.class);
    }
}
