package com.familyfund.core.tenant;

import com.familyfund.core.security.AccountAccess;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.JwtPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import java.util.Arrays;

/** Bounded read authorization. A fresh live identity is required on every invocation. */
@Component
@RequiredArgsConstructor
public class AuthenticatedTenantGuard {
    private final CurrentUserProvider currentUser;
    private final AccountAccess accounts;

    public String requireClan(String... allowedRoles) {
        JwtPrincipal jwt = currentUser.currentJwtPrincipal().orElseThrow(AuthenticatedTenantGuard::denied);
        if (!identity(jwt.accountId()) || !identity(jwt.memberId()) || !identity(jwt.clanId())
                || TenantContext.DEFAULT_CLAN_ID.equals(jwt.clanId())) throw denied();
        AccountAccess.Snapshot live;
        try {
            live = accounts.current();
        } catch (AccessDeniedException ex) {
            throw denied();
        } catch (RuntimeException ex) {
            // Existing generic error mapping uses exception messages; expose no identity-source details.
            throw new RuntimeException("Tenant authorization source unavailable", ex);
        }
        if (live == null || !jwt.accountId().equals(live.accountId())
                || !jwt.memberId().equals(live.memberId()) || !jwt.clanId().equals(live.clanId())
                || !jwt.clanId().equals(TenantContext.getClanId()) || allowedRoles == null
                || Arrays.stream(allowedRoles).noneMatch(role -> role != null
                    && currentUser.hasAuthority(role) && live.roles().contains(role))) throw denied();
        return jwt.clanId();
    }

    private static boolean identity(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,20}");
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Tenant read access denied");
    }
}
