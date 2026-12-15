package com.familyfund.identity.internal.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record VerifyEmailOtpRequest(
        @NotBlank(message = "Địa chỉ email không được để trống")
        @Email(message = "Địa chỉ email không đúng định dạng")
        @Size(max = 150, message = "Email không được vượt quá 150 ký tự")
        String email,

        @NotBlank(message = "Mã OTP không được để trống")
        @Pattern(regexp = "^[0-9]{6}$", message = "Mã OTP phải gồm đúng 6 chữ số")
        String otpCode,

        @NotBlank(message = "Mục đích xác thực không được để trống")
        @Pattern(
                regexp = "^(REGISTER_CREATOR|REGISTER_MEMBER)$",
                message = "Mục đích OTP phải là REGISTER_CREATOR hoặc REGISTER_MEMBER"
        )
        String purpose
) {
}
