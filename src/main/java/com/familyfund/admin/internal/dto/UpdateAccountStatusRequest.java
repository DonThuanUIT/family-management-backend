package com.familyfund.admin.internal.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record UpdateAccountStatusRequest(
        @NotBlank(message = "Trạng thái tài khoản không được để trống")
        @Pattern(
                regexp = "Active|Suspended|Deactivated",
                message = "Trạng thái tài khoản chỉ chấp nhận Active, Suspended hoặc Deactivated"
        )
        String status
) {
}
