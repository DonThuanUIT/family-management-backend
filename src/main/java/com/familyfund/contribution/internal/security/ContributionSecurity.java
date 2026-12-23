package com.familyfund.contribution.internal.security;

import com.familyfund.contribution.internal.entity.Contribution;
import com.familyfund.contribution.internal.repository.ContributionRepository;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.contribution.internal.repository.InKindContributionRepository;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.core.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Security evaluation component for contribution actions requiring contextual event roles (US-50, US-51).
 */
@Slf4j
@Component("contributionSecurity")
@RequiredArgsConstructor
public class ContributionSecurity {

    private final ContributionRepository contributionRepository;
    private final EventQueryService eventQueryService;
    private final CurrentUserProvider currentUserProvider;
    private final ContributionMemberDetailRepository detailRepository;
    private final CashContributionRepository cashRepository;
    private final InKindContributionRepository inKindRepository;
    private final GenealogyQueryService genealogyQueryService;

    public boolean canReadCashReceipt(String receiptNumber) {
        return cashRepository.findByReceiptNumber(receiptNumber)
                .map(c -> canReadContribution(c.getContributionId())).orElse(false);
    }

    public boolean canReadInKindReceipt(String receiptNumber) {
        return inKindRepository.findByReceiptNumber(receiptNumber)
                .map(c -> canReadContribution(c.getContributionId())).orElse(false);
    }

    public boolean canReadContribution(String contributionId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)
                || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) return true;
        if (contributionId == null || contributionId.isBlank()) return false;
        Contribution contribution = contributionRepository.findById(contributionId).orElse(null);
        String memberId = currentUserProvider.currentMemberId().orElse(null);
        if (contribution == null || memberId == null) return false;
        Set<EventRole> roles = eventQueryService.getMemberRolesInEventForRead(contribution.getEventId(), memberId);
        if (roles.stream().anyMatch(r -> r == EventRole.EventTreasurer || r == EventRole.HeadOfOrganizer || r == EventRole.OrganizerMember)) return true;
        if (currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)) {
            String clanId = TenantContext.getClanId();
            Set<String> managed = Set.copyOf(genealogyQueryService.getBranchIdsManagedByMember(clanId, memberId));
            if (managed.isEmpty()) return false;
            java.util.List<String> participants = new java.util.ArrayList<>();
            participants.add(contribution.getPayerMemberId());
            detailRepository.findAllByContributionId(contributionId).forEach(d -> participants.add(d.getMemberId()));
            return participants.stream().allMatch(id -> genealogyQueryService.findMemberSummary(id)
                    .filter(m -> clanId.equals(m.clanId()) && managed.contains(m.branchId())).isPresent());
        }
        return currentUserProvider.hasAuthority(SystemRoles.MEMBER)
                && (memberId.equals(contribution.getPayerMemberId())
                    || detailRepository.findAllByContributionId(contributionId).stream().anyMatch(d -> memberId.equals(d.getMemberId())));
    }

    public boolean canReadEventContributions(String eventId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN) || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) return true;
        String memberId = currentUserProvider.currentMemberId().orElse(null);
        if (eventId == null || memberId == null) return false;
        Set<EventRole> roles = eventQueryService.getMemberRolesInEventForRead(eventId, memberId);
        if (roles.stream().anyMatch(r -> r == EventRole.EventTreasurer || r == EventRole.HeadOfOrganizer || r == EventRole.OrganizerMember)) return true;
        return currentUserProvider.hasAuthority(SystemRoles.MEMBER) || currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD);
    }

    public boolean isMemberScopedRead() {
        return currentUserProvider.hasAuthority(SystemRoles.MEMBER)
                && !currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)
                && !currentUserProvider.hasAuthority(SystemRoles.ADMIN);
    }

    public boolean hasContributionRole(String contributionId, String... roles) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)
                || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return true;
        }

        String currentMemberId = currentUserProvider.currentMemberId().orElse(null);
        if (currentMemberId == null || contributionId == null || contributionId.isBlank()) {
            return false;
        }

        Contribution contribution = contributionRepository.findById(contributionId).orElse(null);
        if (contribution == null || contribution.getEventId() == null) {
            return false;
        }

        Set<String> requiredRoleNames = Arrays.stream(roles).collect(Collectors.toSet());
        Set<EventRole> memberRoles = eventQueryService.getActiveWriteRolesInEvent(contribution.getEventId(), currentMemberId);

        return memberRoles.stream().anyMatch(r -> requiredRoleNames.contains(r.name()));
    }
}
