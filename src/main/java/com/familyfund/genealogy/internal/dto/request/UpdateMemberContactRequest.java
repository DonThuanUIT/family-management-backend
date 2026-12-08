package com.familyfund.genealogy.internal.dto.request;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
public record UpdateMemberContactRequest(
        @Pattern(regexp="0[35789][0-9]{8}", message="Số điện thoại phải có 10 chữ số hợp lệ") String phoneNumber,
        @Email(message="Email không hợp lệ") @Size(max=100, message="Email không được vượt quá 100 ký tự") String email) {
    public UpdateMemberContactRequest {
        phoneNumber = clean(phoneNumber); email = clean(email);
    }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    @Override public String toString() { return "UpdateMemberContactRequest[redacted]"; }
}
