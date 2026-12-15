package com.familyfund.event.internal.security;

import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.internal.entity.EventTask;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.genealogy.api.GenealogyQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.security.access.AccessDeniedException;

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
