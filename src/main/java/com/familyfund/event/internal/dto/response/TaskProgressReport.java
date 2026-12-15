package com.familyfund.event.internal.dto.response;
import java.time.Instant;
import java.util.List;
public record TaskProgressReport(String eventId,String eventName,Instant generatedAt,String status,
        int total,long completed,long overdue,Double averageProgress,int knownProgress,
        List<Row> tasks) {
    public record Row(String taskId,String taskName,String status,String assignedBranchId,String assignedBranchName,
            String assignedMemberId,String assignedMemberName,Instant deadline,Integer progressPercent,
            String progressNote,Instant completedAt,Long delayMinutes) {}
}
