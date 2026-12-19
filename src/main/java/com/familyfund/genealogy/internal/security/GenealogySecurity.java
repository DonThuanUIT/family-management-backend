package com.familyfund.genealogy.internal.security;

import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.genealogy.api.GenealogyQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Contextual security evaluator for genealogy branches.
 * Registered as Spring bean "genealogySecurity" for evaluation in SpEL expressions.
 */
@Slf4j
@Component("genealogySecurity")
@RequiredArgsConstructor
public class GenealogySecurity {

    private final CurrentUserProvider currentUserProvider;
    private final GenealogyQueryService genealogy;

    /**
     * Checks management scope for branch edits and virtual profile creation.
     * System Admins and Clan Heads always have unrestricted access.
     */
    public boolean isBranchRepresentative(String branchId) {
        if (branchId == null || branchId.isBlank()) {
            return false;
        }

        if (currentUserProvider.hasRole(SystemRoles.CLAN_HEAD) || currentUserProvider.hasRole(SystemRoles.ADMIN)) {
            return true;
        }

        if (!currentUserProvider.hasRole(SystemRoles.BRANCH_HEAD)) {
            return false;
        }
        String clanId = TenantContext.getClanId();
        return currentUserProvider.currentMemberId()
                .map(memberId -> genealogy.isBranchInManagedSubtree(clanId, memberId, branchId))
                .orElse(false);
    }
}
