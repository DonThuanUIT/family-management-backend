package com.familyfund.admin.internal.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record UpdateClanStatusRequest(
        @NotBlank(message = "Trạng thái dòng họ không được để trống")
        @Pattern(regexp = "Active|Suspended", message = "Trạng thái dòng họ chỉ chấp nhận Active hoặc Suspended")
        String status
) {
}
