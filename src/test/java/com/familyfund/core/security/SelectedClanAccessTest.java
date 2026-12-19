package com.familyfund.core.security;

import com.familyfund.core.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("unit")
class SelectedClanAccessTest {
    private final CurrentUserProvider user = mock(CurrentUserProvider.class);

    @AfterEach void clear() {
        TenantContext.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    private MockHttpServletRequest select(String clan) {
        TenantContext.setClanId(clan);
        var request = new MockHttpServletRequest();
        request.addHeader("X-Clan-Id", clan);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    private void denied() {
        assertThatThrownBy(() -> SelectedClanAccess.requireClan(user, id -> true))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test void requiresStandaloneAuthenticatedAdminAndOneExistingTarget() {
        when(user.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);
        when(user.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("A", null, null)));
        TenantContext.setClanId("C");
        denied();
        select(TenantContext.DEFAULT_CLAN_ID);
        denied();
        var request = select("C");
        request.addParameter("clanId", "C");
        assertThat(SelectedClanAccess.requireClan(user, "C"::equals)).isEqualTo("C");
        assertThatThrownBy(() -> SelectedClanAccess.requireClan(user, id -> false))
                .isInstanceOf(AccessDeniedException.class);
        request.addHeader("X-Clan-Id", "OTHER");
        denied();
    }

    @Test void neverInfersGlobalPrivilegeFromMissingClaims() {
        select("C");
        when(user.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("A", null, null)));
        denied();
        when(user.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);
        when(user.currentJwtPrincipal()).thenReturn(Optional.empty());
        denied();
        when(user.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("", null, null)));
        denied();
        when(user.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("A", "M", null)));
        denied();
        when(user.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("A", "M", "OTHER")));
        denied();
    }
}
