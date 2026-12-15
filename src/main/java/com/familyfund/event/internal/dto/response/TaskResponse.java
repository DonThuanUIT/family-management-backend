package com.familyfund.event.internal.dto.response;

import com.familyfund.event.api.dto.TaskStatus;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Response DTO representing an event task with enriched assignee names (US-07).
 */
public record TaskResponse(
        String taskId,
        String eventId,
        String taskName,
        String details,
        BigDecimal advanceBudget,
        Instant deadline,
        TaskStatus status,
        String assignedBranchId,
        String assignedBranchName,
        String assignedMemberId,
        String assignedMemberName,
        String createdBy,
        String assignmentResponse, Instant acceptedAt, Instant respondedAt,
        String responseMemberId, String rejectionReason, Integer progressPercent,
        String progressNote, Instant progressUpdatedAt, Instant completedAt,
        boolean canRespond, boolean canUpdateProgress, boolean assignedToMe
) {
    public TaskResponse(String taskId, String eventId, String taskName, String details,
            BigDecimal advanceBudget, Instant deadline, TaskStatus status, String assignedBranchId,
            String assignedBranchName, String assignedMemberId, String assignedMemberName, String createdBy) {
        this(taskId,eventId,taskName,details,advanceBudget,deadline,status,assignedBranchId,assignedBranchName,
            assignedMemberId,assignedMemberName,createdBy,null,null,null,null,null,0,null,null,null,false,false,false);
    }
}

