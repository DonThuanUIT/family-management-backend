package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.DuplicateResourceException;
import com.familyfund.identity.internal.dto.response.SendEmailOtpResponse;
import com.familyfund.identity.internal.entity.EmailOtpVerification;
import com.familyfund.identity.internal.repository.EmailOtpVerificationRepository;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailOtpService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final EmailOtpVerificationRepository otpRepository;
    private final UserAccountRepository userAccountRepository;
    private final EmailDeliveryService emailDeliveryService;

    @Value("${app.otp.ttl-minutes:5}")
    private long otpTtlMinutes = 5;

    @Value("${app.otp.resend-cooldown-seconds:60}")
    private long resendCooldownSeconds = 60;

    @Value("${app.otp.max-attempts:5}")
    private int maxAttempts = 5;

    @Transactional(rollbackFor = Exception.class)
    public SendEmailOtpResponse sendRegistrationOtp(String rawEmail, String purpose) {
        String email = normalizeEmail(rawEmail);
        String cleanPurpose = normalizePurpose(purpose);

        if (userAccountRepository.existsByEmail(email)) {
            throw new DuplicateResourceException("Địa chỉ email '" + email + "' đã được đăng ký tài khoản.");
        }

        Instant now = Instant.now();
        otpRepository.findTopByEmailIgnoreCaseAndPurposeOrderByCreatedAtDesc(email, cleanPurpose)
                .ifPresent(latest -> {
                    long elapsed = Duration.between(latest.getCreatedAt(), now).getSeconds();
                    if (elapsed >= 0 && elapsed < resendCooldownSeconds) {
                        long waitSeconds = resendCooldownSeconds - elapsed;
                        throw new BadRequestException(
                                "Vui lòng đợi " + waitSeconds + " giây trước khi yêu cầu gửi lại mã OTP."
                        );
                    }
                });

        String code = generateSixDigitCode();
        EmailOtpVerification entity = EmailOtpVerification.builder()
                .otpId(UUID.randomUUID().toString())
                .email(email)
                .purpose(cleanPurpose)
                .codeDigest(sha256Hex(code))
                .attemptCount(0)
                .expiresAt(now.plusSeconds(otpTtlMinutes * 60))
                .createdAt(now)
                .build();
        otpRepository.save(entity);

        String deliveryMode = emailDeliveryService.sendRegistrationOtpEmail(email, code, otpTtlMinutes, cleanPurpose);
        return new SendEmailOtpResponse(email, otpTtlMinutes * 60, resendCooldownSeconds, deliveryMode);
    }

    @Scheduled(cron = "${app.otp.cleanup-cron:0 0 * * * *}")
    @Transactional
    public void cleanupExpiredOtps() {
        Instant cutoff = Instant.now().minus(Duration.ofHours(24));
        long deleted = otpRepository.deleteByExpiresAtBefore(cutoff);
        if (deleted > 0) {
            log.info("Cleaned up {} expired registration OTP records older than 24h", deleted);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void verifyOtp(String rawEmail, String rawCode, String purpose) {
        EmailOtpVerification record = validateOtpRecord(rawEmail, rawCode, purpose);
        if (record.getVerifiedAt() == null) {
            record.setVerifiedAt(Instant.now());
            otpRepository.save(record);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void verifyAndConsumeOtp(String rawEmail, String rawCode, String purpose) {
        EmailOtpVerification record = validateOtpRecord(rawEmail, rawCode, purpose);
        Instant now = Instant.now();
        if (record.getVerifiedAt() == null) {
            record.setVerifiedAt(now);
        }
        record.setConsumedAt(now);
        otpRepository.save(record);
    }

    private EmailOtpVerification validateOtpRecord(String rawEmail, String rawCode, String purpose) {
        String email = normalizeEmail(rawEmail);
        String cleanPurpose = normalizePurpose(purpose);
        String code = rawCode == null ? "" : rawCode.trim();
        if (!code.matches("^[0-9]{6}$")) {
            throw new BadRequestException("Mã OTP phải gồm đúng 6 chữ số.");
        }

        EmailOtpVerification record = otpRepository
                .findTopByEmailIgnoreCaseAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(email, cleanPurpose)
                .orElseThrow(() -> new BadRequestException(
                        "Chưa tìm thấy mã OTP hợp lệ cho email '" + email + "'. Vui lòng bấm gửi mã OTP trước."
                ));

        Instant now = Instant.now();
        if (record.getExpiresAt().isBefore(now)) {
            throw new BadRequestException("Mã OTP đã hết hạn. Vui lòng yêu cầu gửi mã OTP mới.");
        }
        if (record.getAttemptCount() >= maxAttempts) {
            throw new BadRequestException("Bạn đã nhập sai mã OTP quá số lần cho phép. Vui lòng gửi lại mã mới.");
        }

        byte[] expected = record.getCodeDigest().getBytes(StandardCharsets.UTF_8);
        byte[] actual = sha256Hex(code).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, actual)) {
            int nextAttempts = record.getAttemptCount() + 1;
            record.setAttemptCount(nextAttempts);
            otpRepository.save(record);
            int remaining = Math.max(0, maxAttempts - nextAttempts);
            if (remaining == 0) {
                throw new BadRequestException("Mã OTP không chính xác và đã hết lượt thử. Vui lòng gửi lại mã mới.");
            }
            throw new BadRequestException("Mã OTP không chính xác. Bạn còn " + remaining + " lần thử.");
        }
        return record;
    }

    private String normalizeEmail(String email) {
        if (email == null || email.trim().isEmpty()) {
            throw new BadRequestException("Địa chỉ email không được để trống.");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizePurpose(String purpose) {
        if (purpose == null || purpose.trim().isEmpty()) {
            return EmailOtpVerification.PURPOSE_REGISTER_CREATOR;
        }
        return purpose.trim().toUpperCase(Locale.ROOT);
    }

    private static String generateSixDigitCode() {
        return String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
