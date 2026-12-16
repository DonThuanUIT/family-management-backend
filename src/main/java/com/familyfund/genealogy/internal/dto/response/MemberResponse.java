package com.familyfund.genealogy.internal.dto.response;

import lombok.Builder;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Read model of table `members`. branchId comes from members.branch_id;
 * branchName and clanId are resolved from the related family_branches row.
 * Includes privacy metadata and contact fields for US-25.
 */
@Builder(toBuilder = true)
public record MemberResponse(
        String memberId,
        String fullName,
        LocalDate dateOfBirth,
        String gender,
        Integer generation,
        String status,
        LocalDate deathDate,
        String deathDateLunar,
        String burialPlace,
        String branchId,
        String branchName,
        String clanId,
        Boolean isPlaceholder,
        Instant createdAt,
        String phoneNumber,
        String email,
        MemberFieldVisibility fieldVisibility,
        String avatarUrl,
        String parentMemberId
) {
    public MemberResponse(
            String memberId,
            String fullName,
            LocalDate dateOfBirth,
            String gender,
            Integer generation,
            String status,
            LocalDate deathDate,
            String deathDateLunar,
            String burialPlace,
            String branchId,
            String branchName,
            String clanId,
            Boolean isPlaceholder,
            Instant createdAt,
            String phoneNumber,
            String email,
            MemberFieldVisibility fieldVisibility,
            String avatarUrl
    ) {
        this(memberId, fullName, dateOfBirth, gender, generation, status, deathDate, deathDateLunar, burialPlace,
                branchId, branchName, clanId, isPlaceholder, createdAt, phoneNumber, email, fieldVisibility,
                avatarUrl, null);
    }
}
