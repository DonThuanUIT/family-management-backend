package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.DuplicateResourceException;
import com.familyfund.identity.internal.dto.response.SendEmailOtpResponse;
import com.familyfund.identity.internal.entity.EmailOtpVerification;
import com.familyfund.identity.internal.repository.EmailOtpVerificationRepository;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class EmailOtpServiceTest {

    @Mock
    private EmailOtpVerificationRepository otpRepository;

    @Mock
    private UserAccountRepository userAccountRepository;

    @Mock
    private EmailDeliveryService emailDeliveryService;

    @InjectMocks
    private EmailOtpService emailOtpService;

    @Test
    @DisplayName("Sends OTP and stores hashed code using EmailDeliveryService")
    void sendRegistrationOtp_Success_Resend() {
        when(userAccountRepository.existsByEmail("test@example.com")).thenReturn(false);
        when(otpRepository.findTopByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc("test@example.com", "REGISTER_CREATOR"))
                .thenReturn(Optional.empty());
        when(emailDeliveryService.sendRegistrationOtpEmail(eq("test@example.com"), anyString(), eq(5L), eq("REGISTER_CREATOR")))
                .thenReturn("RESEND");

        SendEmailOtpResponse response = emailOtpService.sendRegistrationOtp("Test@Example.com", "REGISTER_CREATOR");

        assertEquals("test@example.com", response.email());
        assertEquals("RESEND", response.deliveryMode());
        assertEquals(300, response.expiresInSeconds());
        assertEquals(60, response.resendCooldownSeconds());

        ArgumentCaptor<EmailOtpVerification> captor = ArgumentCaptor.forClass(EmailOtpVerification.class);
        verify(otpRepository).save(captor.capture());
        assertEquals(64, captor.getValue().getCodeDigest().length());
    }

    @Test
    @DisplayName("Rejects sending OTP when email is already registered")
    void sendRegistrationOtp_DuplicateEmail_Throws() {
        when(userAccountRepository.existsByEmail("taken@example.com")).thenReturn(true);

        assertThrows(DuplicateResourceException.class,
                () -> emailOtpService.sendRegistrationOtp("taken@example.com", "REGISTER_CREATOR"));
        verify(otpRepository, never()).save(any());
    }

    @Test
    @DisplayName("Enforces resend cooldown within 60 seconds")
    void sendRegistrationOtp_CooldownActive_Throws() {
        when(userAccountRepository.existsByEmail("test@example.com")).thenReturn(false);
        EmailOtpVerification recent = EmailOtpVerification.builder()
                .otpId("otp-1")
                .email("test@example.com")
                .purpose("REGISTER_CREATOR")
                .createdAt(Instant.now().minusSeconds(15))
                .expiresAt(Instant.now().plusSeconds(285))
                .build();
        when(otpRepository.findTopByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc("test@example.com", "REGISTER_CREATOR"))
                .thenReturn(Optional.of(recent));

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> emailOtpService.sendRegistrationOtp("test@example.com", "REGISTER_CREATOR"));
        assertTrue(ex.getMessage().contains("giây"));
    }

    @Test
    @DisplayName("Verifies and consumes matching OTP code")
    void verifyAndConsumeOtp_Success() throws Exception {
        String code = "123456";
        String digest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8))
        );
        EmailOtpVerification record = EmailOtpVerification.builder()
                .otpId("otp-2")
                .email("test@example.com")
                .purpose("REGISTER_CREATOR")
                .codeDigest(digest)
                .attemptCount(0)
                .createdAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(290))
                .build();
        when(otpRepository.findTopByEmailIgnoreCaseAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(
                "test@example.com", "REGISTER_CREATOR")).thenReturn(Optional.of(record));

        emailOtpService.verifyAndConsumeOtp("test@example.com", "123456", "REGISTER_CREATOR");

        assertNotNull(record.getVerifiedAt());
        assertNotNull(record.getConsumedAt());
        verify(otpRepository).save(record);
    }

    @Test
    @DisplayName("Rejects wrong OTP code and increments attemptCount")
    void verifyOtp_WrongCode_IncrementsAttempts() throws Exception {
        String digest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest("654321".getBytes(StandardCharsets.UTF_8))
        );
        EmailOtpVerification record = EmailOtpVerification.builder()
                .otpId("otp-3")
                .email("test@example.com")
                .purpose("REGISTER_CREATOR")
                .codeDigest(digest)
                .attemptCount(0)
                .createdAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(290))
                .build();
        when(otpRepository.findTopByEmailIgnoreCaseAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(
                "test@example.com", "REGISTER_CREATOR")).thenReturn(Optional.of(record));

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> emailOtpService.verifyOtp("test@example.com", "111111", "REGISTER_CREATOR"));
        assertTrue(ex.getMessage().contains("4 lần thử"));
        assertEquals(1, record.getAttemptCount());
    }
}
