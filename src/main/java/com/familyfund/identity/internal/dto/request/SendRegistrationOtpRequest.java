package com.familyfund.identity.internal.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record SendRegistrationOtpRequest(
        @NotBlank(message = "Số điện thoại hoặc Email nhận OTP không được để trống")
        String destination,

        @NotBlank(message = "Kênh gửi OTP không được để trống")
        @Pattern(regexp = "^(PHONE|EMAIL)$", message = "Kênh gửi OTP phải là PHONE hoặc EMAIL")
        String channel
) {
}
