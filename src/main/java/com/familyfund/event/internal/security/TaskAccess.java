package com.familyfund.event.internal.security;

import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.internal.entity.EventTask;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.genealogy.api.GenealogyQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.security.access.AccessDeniedException;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

@Component
@RequiredArgsConstructor
public class TaskAccess {
    private final CurrentUserProvider current;
    private final GenealogyQueryService genealogy;
    private final EventPersonnelRepository personnel;
    public String clan() {
        String clan=TenantContext.getClanId();
        current.currentJwtPrincipal().ifPresent(p -> {
            if (!java.util.Objects.equals(clan,p.clanId())) throw denied();
        });
        return clan;
    }
    private static final Set<EventRole> FULL_READ_ROLES = Set.of(
            EventRole.HeadOfOrganizer, EventRole.OrganizerMember, EventRole.EventTreasurer);

    /** Resolve once per request, after validating event ownership in the current clan. */
    public Predicate<EventTask> readScope(String eventId, String clan, List<EventTask> candidates) {
        if (current.hasAuthority(SystemRoles.ADMIN) || current.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return task -> true;
        }
        String caller = current.currentMemberId().filter(id -> !id.isBlank()).orElse(null);
        if (caller == null) {
            return task -> false;
        }
        // Read-only personnel retain visibility, never management or worker privileges.
        if (personnel.findAllByEventIdAndMemberId(eventId, caller).stream()
                .anyMatch(p -> p.getEventRole() != null && FULL_READ_ROLES.contains(p.getEventRole()))) {
            return task -> true;
        }
        if (!current.hasAuthority(SystemRoles.BRANCH_HEAD)) {
            boolean member = current.hasAuthority(SystemRoles.MEMBER);
            return task -> member && caller.equals(task.getAssignedMemberId());
        }

        var branches = new HashSet<>(genealogy.getBranchIdsManagedByMember(clan, caller));
        branches.removeIf(id -> id == null || id.isBlank());
        if (branches.isEmpty()) {
            return task -> false;
        }
        var memberIds = candidates.stream().map(EventTask::getAssignedMemberId)
                .filter(Objects::nonNull).distinct().toList();
        var members = genealogy.findMemberSummaries(memberIds);
        return task -> {
            if (branches.contains(task.getAssignedBranchId())) {
                return true;
            }
            String id = task.getAssignedMemberId();
            var member = id == null ? null : members.get(id);
            return member != null && clan.equals(member.clanId()) && branches.contains(member.branchId());
        };
    }

    public boolean canWork(EventTask task, String clan) {
        String caller=current.currentMemberId().orElse(null);
        if(caller==null)return false;
        if(task.getAssignedMemberId()!=null)return caller.equals(task.getAssignedMemberId());
        if(task.getAssignedBranchId()==null || !current.hasAuthority(SystemRoles.BRANCH_HEAD))return false;
        return genealogy.findBranchByIdAndClanId(task.getAssignedBranchId(),clan)
            .map(b -> caller.equals(b.representativeMemberId())).orElse(false);
    }
    public boolean canManage(String eventId) {
        if(current.hasAuthority(SystemRoles.CLAN_HEAD)||current.hasAuthority(SystemRoles.ADMIN))return true;
        return current.currentMemberId().map(id -> personnel.findAllByEventIdAndMemberId(eventId,id).stream()
            .anyMatch(p -> !Boolean.TRUE.equals(p.getIsReadOnly()) &&
                (p.getEventRole()==com.familyfund.event.api.dto.EventRole.HeadOfOrganizer ||
                 p.getEventRole()==com.familyfund.event.api.dto.EventRole.OrganizerMember))).orElse(false);
    }
    public void requireWorker(EventTask task,String clan) { if(!canWork(task,clan))throw denied(); }
    public static AccessDeniedException denied(){return new AccessDeniedException("Bạn không có quyền thực hiện công việc này");}
}
