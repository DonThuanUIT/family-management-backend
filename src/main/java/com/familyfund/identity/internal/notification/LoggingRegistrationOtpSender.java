package com.familyfund.identity.internal.notification;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class LoggingRegistrationOtpSender implements RegistrationOtpSender {

    @Override
    public void sendOtp(String destination, String channel, String otpCode) {
        log.info("Registration OTP dispatched via [{}] to [{}] (code length={})",
                channel, maskDestination(destination), otpCode != null ? otpCode.length() : 0);
    }

    static String maskDestination(String destination) {
        if (destination == null || destination.isBlank()) {
            return "***";
        }
        String trimmed = destination.trim();
        int atIdx = trimmed.indexOf('@');
        if (atIdx > 1) {
            return trimmed.substring(0, 2) + "***" + trimmed.substring(atIdx);
        }
        if (trimmed.length() <= 4) {
            return "***";
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 2);
    }
}
