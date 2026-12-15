package com.familyfund.identity.internal.notification;

public interface RegistrationOtpSender {

    void sendOtp(String destination, String channel, String otpCode);
}
