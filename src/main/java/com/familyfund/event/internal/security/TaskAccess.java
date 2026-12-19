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

    public record TaskScope(Predicate<EventTask> readable, Predicate<EventTask> worker) {}

    /** Resolve both predicates once per event request, including for multi-role users. */
    public TaskScope readScope(String eventId, String clan, List<EventTask> candidates) {
        String caller = current.currentMemberId().filter(id -> !id.isBlank()).orElse(null);
        boolean branchHead = caller != null && current.hasAuthority(SystemRoles.BRANCH_HEAD);
        Set<String> branches = branchHead
                ? new HashSet<>(genealogy.getBranchIdsManagedByMember(clan, caller)) : Set.of();
        Predicate<EventTask> worker = task -> isWorker(task, caller, branches);
        if (current.hasAuthority(SystemRoles.ADMIN) || current.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return new TaskScope(task -> true, worker);
        }
        if (caller == null) {
            return new TaskScope(task -> false, worker);
        }
        if (personnel.findAllByEventIdAndMemberId(eventId, caller).stream()
                .anyMatch(p -> p.getEventRole() != null && FULL_READ_ROLES.contains(p.getEventRole()))) {
            return new TaskScope(task -> true, worker);
        }
        if (!branchHead) {
            boolean member = current.hasAuthority(SystemRoles.MEMBER);
            return new TaskScope(task -> member && caller.equals(task.getAssignedMemberId()), worker);
        }
        branches.removeIf(id -> id == null || id.isBlank());
        if (branches.isEmpty()) {
            return new TaskScope(task -> false, worker);
        }
        var memberIds = candidates.stream().map(EventTask::getAssignedMemberId)
                .filter(Objects::nonNull).distinct().toList();
        var members = genealogy.findMemberSummaries(memberIds);
        return new TaskScope(task -> {
            if (branches.contains(task.getAssignedBranchId())) {
                return true;
            }
            String id = task.getAssignedMemberId();
            var member = id == null ? null : members.get(id);
            return member != null && clan.equals(member.clanId()) && branches.contains(member.branchId());
        }, worker);
    }

    private static boolean isWorker(EventTask task, String caller, Set<String> branches) {
        if (caller == null) return false;
        if (task.getAssignedMemberId() != null) return caller.equals(task.getAssignedMemberId());
        String branch = task.getAssignedBranchId();
        return branch != null && !branch.isBlank() && branches.contains(branch);
    }

    public boolean canWork(EventTask task, String clan) {
        String caller = current.currentMemberId().filter(id -> !id.isBlank()).orElse(null);
        Set<String> branches = caller != null && task.getAssignedMemberId() == null
                && task.getAssignedBranchId() != null && current.hasAuthority(SystemRoles.BRANCH_HEAD)
                ? new HashSet<>(genealogy.getBranchIdsManagedByMember(clan, caller)) : Set.of();
        return isWorker(task, caller, branches);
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
