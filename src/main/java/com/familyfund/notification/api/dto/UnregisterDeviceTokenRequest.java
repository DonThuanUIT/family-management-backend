package com.familyfund.notification.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;

/**
 * Payload of {@code DELETE /api/v1/notifications/device-tokens}: deactivates the caller's FCM registration token
 * without exposing the token in the request URL query string (US-39 / issue #289).
 *
 * @param fcmToken Firebase Cloud Messaging registration token obtained by the client SDK
 */
@Builder
public record UnregisterDeviceTokenRequest(

        // fcm_token VARCHAR(255) NOT NULL UNIQUE
        @NotBlank(message = "FCM token must not be blank")
        @Size(max = 255, message = "FCM token must not exceed 255 characters")
        String fcmToken
) {}
