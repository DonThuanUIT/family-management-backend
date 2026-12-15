package com.familyfund.identity.internal.service;

import com.familyfund.identity.internal.dto.request.SendRegistrationOtpRequest;
import com.familyfund.identity.internal.dto.response.SendRegistrationOtpResponse;

public interface RegistrationOtpService {

    SendRegistrationOtpResponse sendOtp(SendRegistrationOtpRequest request);

    void verifyAndConsume(String challengeId, String phoneNumber, String email, String otpCode);
}
