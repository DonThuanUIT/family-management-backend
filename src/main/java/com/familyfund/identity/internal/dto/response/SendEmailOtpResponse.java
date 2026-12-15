package com.familyfund.identity.internal.dto.response;

public record SendEmailOtpResponse(
        String email,
        long expiresInSeconds,
        long resendCooldownSeconds,
        String deliveryMode
) {
}
