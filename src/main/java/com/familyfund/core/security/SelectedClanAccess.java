package com.familyfund.core.security;

import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Collections;
import java.util.function.Predicate;

/** Opt-in scope for member, import, genealogy report and event task operations only. */
public final class SelectedClanAccess {
    private SelectedClanAccess() {}

    public static String requireClan(CurrentUserProvider current, Predicate<String> clanExists) {
        String clan = TenantContext.getClanId();
        JwtPrincipal jwt = current.currentJwtPrincipal().orElse(null);
        if (!current.hasAuthority(SystemRoles.ADMIN)) {
            if (jwt != null && !clan.equals(jwt.clanId())) throw denied();
            return clan;
        }
        if (jwt == null || jwt.accountId() == null || jwt.accountId().isBlank()) throw denied();

        // The tenant filter selects one value. Check all supplied values before trusting it.
        HttpServletRequest request = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes web
                ? web.getRequest() : null;
        boolean explicit = false;
        if (request != null) {
            for (String header : Collections.list(request.getHeaders(TenantFilter.HEADER_CLAN_ID))) {
                if (!clan.equals(header)) throw denied();
                explicit = true;
            }
            String[] parameters = request.getParameterValues(TenantFilter.PARAM_CLAN_ID);
            if (parameters != null) {
                for (String parameter : parameters) {
                    if (!clan.equals(parameter)) throw denied();
                    explicit = true;
                }
            }
        }
        if (jwt.clanId() != null) {
            if (!clan.equals(jwt.clanId())) throw denied();
            return clan;
        }
        if (jwt.memberId() != null || !explicit || TenantContext.DEFAULT_CLAN_ID.equals(clan)
                || !clanExists.test(clan)) throw denied();
        return clan;
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Không có quyền thao tác trong dòng họ yêu cầu");
    }
}
