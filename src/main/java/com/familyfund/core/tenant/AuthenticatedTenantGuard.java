package com.familyfund.core.tenant;

import com.familyfund.core.security.AccountAccess;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.JwtPrincipal;
import com.familyfund.core.security.SystemRoles;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import java.util.Arrays;
import java.util.Collections;

/** Bounded read authorization. A fresh live identity is required on every invocation. */
@Component
@RequiredArgsConstructor
public class AuthenticatedTenantGuard {
    private final CurrentUserProvider currentUser;
    private final AccountAccess accounts;

    public String requireClan(String... allowedRoles) {
        return requireClan(false, allowedRoles);
    }

    /** Only event reports may read the seeded clan with a verified member binding. */
    public String requireEventReportClan() {
        return requireClan(true, SystemRoles.CLAN_HEAD, SystemRoles.BRANCH_HEAD,
                SystemRoles.MEMBER, SystemRoles.ADMIN);
    }

    private String requireClan(boolean eventReport, String... allowedRoles) {
        JwtPrincipal jwt = currentUser.currentJwtPrincipal().orElseThrow(AuthenticatedTenantGuard::denied);
        if (jwt.clanId() == null && jwt.memberId() == null && currentUser.hasAuthority(SystemRoles.ADMIN)) {
            return requireGlobalAdminTargetClan(jwt, allowedRoles);
        }
        if (!identity(jwt.accountId()) || !identity(jwt.memberId()) || !identity(jwt.clanId())
                || (TenantContext.DEFAULT_CLAN_ID.equals(jwt.clanId())
                    && (!eventReport || !TenantContext.hasExplicitClan()))) throw denied();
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

    private String requireGlobalAdminTargetClan(JwtPrincipal jwt, String... allowedRoles) {
        if (!identity(jwt.accountId())
                || allowedRoles == null
                || Arrays.stream(allowedRoles).noneMatch(SystemRoles.ADMIN::equals)) {
            throw denied();
        }
        String requestedClan = TenantContext.getClanId();
        if (!identity(requestedClan) || TenantContext.DEFAULT_CLAN_ID.equals(requestedClan)) {
            throw denied();
        }
        HttpServletRequest request = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes web
                ? web.getRequest() : null;
        if (request != null) {
            boolean explicit = false;
            for (String header : Collections.list(request.getHeaders(TenantFilter.HEADER_CLAN_ID))) {
                if (!requestedClan.equals(header)) throw denied();
                explicit = true;
            }
            String[] params = request.getParameterValues(TenantFilter.PARAM_CLAN_ID);
            if (params != null) {
                for (String param : params) {
                    if (!requestedClan.equals(param)) throw denied();
                    explicit = true;
                }
            }
            if (!explicit) throw denied();
        }
        AccountAccess.Snapshot live;
        try {
            live = accounts.currentAccount();
        } catch (AccessDeniedException ex) {
            throw denied();
        } catch (RuntimeException ex) {
            throw new RuntimeException("Tenant authorization source unavailable", ex);
        }
        if (live == null || !jwt.accountId().equals(live.accountId())
                || live.memberId() != null || live.clanId() != null
                || !live.hasRole(SystemRoles.ADMIN)) {
            throw denied();
        }
        return requestedClan;
    }

    private static boolean identity(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,20}");
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Tenant read access denied");
    }
}
