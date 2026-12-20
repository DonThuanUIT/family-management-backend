package com.familyfund.genealogy.internal.security;

import com.familyfund.core.security.SelectedClanAccess;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.JwtTokenProvider;
import com.familyfund.core.security.MemberLinkedPrincipal;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.genealogy.api.GenealogyQueryService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** Action-specific policy. Never grants permissions from client tenant hints or names. */
@Component
@RequiredArgsConstructor
public class MemberDemographicsAuthorization {
    private final JwtTokenProvider tokens;
    private final CurrentUserProvider currentUser;
    private final GenealogyQueryService genealogy;
    private final HttpServletRequest request;

    public String requireAuthenticatedTenant() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        String authorization = request.getHeader("Authorization");
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof MemberLinkedPrincipal principal)
                || authorization == null || !authorization.startsWith("Bearer ")) {
            throw denied();
        }
        Claims claims;
        try {
            // getClaims verifies the signature and expiration; the filter already verified the session.
            claims = tokens.getClaims(authorization.substring(7).trim());
        } catch (RuntimeException ex) {
            throw denied();
        }
        String clanId = claims.get("clanId", String.class);
        if (claims.getSubject() == null
                || "REFRESH".equals(claims.get("tokenType", String.class))
                || !claims.getSubject().equals(principal.getAccountId())
                || !Objects.equals(claims.get("memberId", String.class), principal.getMemberId())) {
            throw denied();
        }
        if (currentUser.hasAuthority(SystemRoles.ADMIN)) {
            var jwt = currentUser.currentJwtPrincipal().orElseThrow(MemberDemographicsAuthorization::denied);
            if (!Objects.equals(clanId, jwt.clanId())) throw denied();
            return SelectedClanAccess.requireClan(currentUser, id -> genealogy.getClanName(id).isPresent());
        }
        if (clanId == null || clanId.isBlank()) throw denied();
        for (String hint : new String[]{request.getHeader("X-Clan-Id"), request.getParameter("clanId")}) {
            if (hint != null && !hint.isBlank() && !clanId.equals(hint)) {
                throw denied();
            }
        }
        if (!currentUser.hasAuthority(SystemRoles.CLAN_HEAD)
                && !currentUser.hasAuthority(SystemRoles.BRANCH_HEAD)) {
            throw denied();
        }
        return clanId;
    }

    public void requireBranchScope(String clanId, String branchId) {
        if (currentUser.hasAuthority(SystemRoles.CLAN_HEAD) || currentUser.hasAuthority(SystemRoles.ADMIN)) {
            return;
        }
        String caller = currentUser.currentMemberId().orElseThrow(MemberDemographicsAuthorization::denied);
        if (!currentUser.hasAuthority(SystemRoles.BRANCH_HEAD)
                || !genealogy.isBranchInManagedSubtree(clanId, caller, branchId)) {
            throw denied();
        }
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Không có quyền chỉnh sửa nhân khẩu trong phạm vi yêu cầu");
    }
}
