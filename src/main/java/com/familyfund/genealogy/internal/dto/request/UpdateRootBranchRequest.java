package com.familyfund.genealogy.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;

@Builder
public record UpdateRootBranchRequest(
        @NotBlank(message = "Root branch name must not be blank")
        @Size(max = 100, message = "Root branch name must not exceed 100 characters")
        String branchName,

        @Size(max = 1000, message = "Description must not exceed 1000 characters")
        String description,

        String representativeId,

        Boolean transferRepresentative,

        String previousBranchReplacementRepresentativeId
) {}
