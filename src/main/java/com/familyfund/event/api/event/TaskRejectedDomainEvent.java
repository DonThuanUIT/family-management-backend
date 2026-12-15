package com.familyfund.event.api.event;
import java.util.List;
public record TaskRejectedDomainEvent(String clanId,String eventId,String taskId,String taskName,
 String reason,String createdByAccountId,List<String> organizerMemberIds) {
 public TaskRejectedDomainEvent { organizerMemberIds=List.copyOf(organizerMemberIds); }
 @Override public String toString(){return "TaskRejectedDomainEvent[redacted]";}
}
