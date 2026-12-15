package com.familyfund.identity.api.event;

import java.time.Instant;

/**
 * Published after a new branch join request is submitted so clan heads, admins, and the target branch representative
 * can be notified to review it (US-17 / US-39).
 *
 * @param requestId        the submitted join request ID
 * @param accountId        the applicant's temporary account ID
 * @param fullName         the applicant's full name
 * @param phoneNumber      the applicant's phone number
 * @param clanId           tenant scope
 * @param targetBranchId   the proposed branch ID
 * @param targetBranchName display name of the proposed branch, may be null
 * @param proposalType     proposal type name (e.g., ExistingBranch, NewChildBranch), may be null
 * @param submittedAt      submission timestamp
 */
public record JoinRequestSubmittedDomainEvent(
        String requestId,
        String accountId,
        String fullName,
        String phoneNumber,
        String clanId,
        String targetBranchId,
        String targetBranchName,
        String proposalType,
        Instant submittedAt
) {}
