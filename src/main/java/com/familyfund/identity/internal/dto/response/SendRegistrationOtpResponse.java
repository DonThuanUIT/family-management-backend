package com.familyfund.identity.internal.dto.response;

public record SendRegistrationOtpResponse(
        String challengeId,
        String maskedDestination,
        String channel,
        int expiresInSeconds,
        String debugOtp
) {
}
