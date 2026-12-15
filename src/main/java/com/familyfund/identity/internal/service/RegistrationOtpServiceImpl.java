package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.identity.internal.dto.request.SendRegistrationOtpRequest;
import com.familyfund.identity.internal.dto.response.SendRegistrationOtpResponse;
import com.familyfund.identity.internal.notification.LoggingRegistrationOtpSender;
import com.familyfund.identity.internal.notification.RegistrationOtpSender;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class RegistrationOtpServiceImpl implements RegistrationOtpService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration OTP_TTL = Duration.ofMinutes(5);
    private static final Duration RATE_LIMIT_WINDOW = Duration.ofMinutes(15);
    private static final int MAX_REQUESTS_PER_WINDOW = 5;
    private static final int MAX_VERIFY_ATTEMPTS = 5;
    private static final Pattern PHONE_PATTERN = Pattern.compile("^[0-9+]{8,15}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final JdbcClient jdbcClient;
    private final UserAccountRepository userAccountRepository;
    private final RegistrationOtpSender otpSender;

    @Value("${app.otp.expose-debug-code:true}")
    private boolean exposeDebugCode = true;

    private record OtpChallengeRow(
            String challengeId,
            String destination,
            String channel,
            String codeDigest,
            Instant expiresAt,
            int attempts,
            Instant consumedAt
    ) {}

    @Override
    @Transactional
    public SendRegistrationOtpResponse sendOtp(SendRegistrationOtpRequest request) {
        String channel = request.channel().trim().toUpperCase();
        String destination = normalizeDestination(request.destination(), channel);

        if ("PHONE".equals(channel)) {
            if (!PHONE_PATTERN.matcher(destination).matches()) {
                throw new BadRequestException("Số điện thoại nhận OTP không hợp lệ (8-15 chữ số)");
            }
            if (userAccountRepository.existsByPhoneNumber(destination)) {
                throw new BadRequestException("Số điện thoại '" + destination + "' đã được đăng ký tài khoản");
            }
        } else if ("EMAIL".equals(channel)) {
            if (!EMAIL_PATTERN.matcher(destination).matches()) {
                throw new BadRequestException("Địa chỉ email nhận OTP không đúng định dạng");
            }
            if (userAccountRepository.existsByEmail(destination)) {
                throw new BadRequestException("Địa chỉ email '" + destination + "' đã được đăng ký tài khoản");
            }
        } else {
            throw new BadRequestException("Kênh gửi OTP phải là PHONE hoặc EMAIL");
        }

        Instant windowStart = Instant.now().minus(RATE_LIMIT_WINDOW);
        Integer recentCount = jdbcClient.sql("""
                SELECT COUNT(*) FROM registration_otp_challenges
                WHERE destination = :dest AND created_at >= :windowStart
                """)
                .param("dest", destination)
                .param("windowStart", Timestamp.from(windowStart))
                .query(Integer.class)
                .single();
        if (recentCount != null && recentCount >= MAX_REQUESTS_PER_WINDOW) {
            throw new BadRequestException("Bạn đã yêu cầu mã OTP quá nhiều lần. Vui lòng thử lại sau 15 phút.");
        }

        String otpCode = String.format("%06d", RANDOM.nextInt(1_000_000));
        String challengeId = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plus(OTP_TTL);

        jdbcClient.sql("""
                INSERT INTO registration_otp_challenges (challenge_id, destination, channel, code_digest, expires_at)
                VALUES (:id, :dest, :channel, :digest, :expiresAt)
                """)
                .param("id", challengeId)
                .param("dest", destination)
                .param("channel", channel)
                .param("digest", sha256Hex(otpCode))
                .param("expiresAt", Timestamp.from(expiresAt))
                .update();

        otpSender.sendOtp(destination, channel, otpCode);
        return new SendRegistrationOtpResponse(
                challengeId,
                maskDestination(destination),
                channel,
                (int) OTP_TTL.toSeconds(),
                exposeDebugCode ? otpCode : null
        );
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BadRequestException.class)
    public void verifyAndConsume(String challengeId, String phoneNumber, String email, String otpCode) {
        if (challengeId == null || challengeId.isBlank() || otpCode == null || otpCode.isBlank()) {
            throw new BadRequestException("Vui lòng gửi và nhập mã xác thực OTP trước khi khởi lập dòng họ");
        }
        String trimmedChallengeId = challengeId.trim();
        String trimmedCode = otpCode.trim();

        OtpChallengeRow row = jdbcClient.sql("""
                SELECT challenge_id, destination, channel, code_digest, expires_at, attempts, consumed_at
                FROM registration_otp_challenges
                WHERE challenge_id = :id
                FOR UPDATE
                """)
                .param("id", trimmedChallengeId)
                .query((rs, rowNum) -> new OtpChallengeRow(
                        rs.getString("challenge_id"),
                        rs.getString("destination"),
                        rs.getString("channel"),
                        rs.getString("code_digest"),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getInt("attempts"),
                        rs.getTimestamp("consumed_at") != null ? rs.getTimestamp("consumed_at").toInstant() : null
                ))
                .optional()
                .orElseThrow(() -> new BadRequestException("Mã xác thực OTP không tồn tại hoặc đã hết hạn"));

        if (row.consumedAt() != null) {
            throw new BadRequestException("Mã OTP này đã được sử dụng. Vui lòng yêu cầu mã mới.");
        }
        if (row.expiresAt().isBefore(Instant.now())) {
            throw new BadRequestException("Mã xác thực OTP đã hết hạn (5 phút). Vui lòng gửi lại mã mới.");
        }
        if (row.attempts() >= MAX_VERIFY_ATTEMPTS) {
            throw new BadRequestException("Mã OTP đã bị khóa do nhập sai quá 5 lần. Vui lòng gửi lại mã mới.");
        }

        String expectedDestination = "EMAIL".equals(row.channel())
                ? normalizeDestination(email, "EMAIL")
                : normalizeDestination(phoneNumber, "PHONE");
        if (expectedDestination == null || !expectedDestination.equals(row.destination())) {
            throw new BadRequestException("Số điện thoại/Email đăng ký không khớp với nơi đã nhận mã OTP");
        }

        String providedDigest = sha256Hex(trimmedCode);
        if (!MessageDigest.isEqual(
                row.codeDigest().getBytes(StandardCharsets.US_ASCII),
                providedDigest.getBytes(StandardCharsets.US_ASCII))) {
            int nextAttempts = row.attempts() + 1;
            jdbcClient.sql("UPDATE registration_otp_challenges SET attempts = :attempts WHERE challenge_id = :id")
                    .param("attempts", nextAttempts)
                    .param("id", trimmedChallengeId)
                    .update();
            int remaining = MAX_VERIFY_ATTEMPTS - nextAttempts;
            if (remaining <= 0) {
                throw new BadRequestException("Mã OTP không đúng. Mã đã bị khóa do nhập sai quá 5 lần, vui lòng gửi lại mã mới.");
            }
            throw new BadRequestException("Mã xác thực OTP không chính xác (còn " + remaining + " lần thử)");
        }

        int consumed = jdbcClient.sql("""
                UPDATE registration_otp_challenges
                SET consumed_at = CURRENT_TIMESTAMP
                WHERE challenge_id = :id AND consumed_at IS NULL
                """)
                .param("id", trimmedChallengeId)
                .update();
        if (consumed == 0) {
            throw new BadRequestException("Mã OTP này đã được sử dụng. Vui lòng yêu cầu mã mới.");
        }
    }

    private static String normalizeDestination(String raw, String channel) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        return "EMAIL".equals(channel) ? trimmed.toLowerCase() : trimmed;
    }

    private static String maskDestination(String destination) {
        if (destination == null || destination.isBlank()) {
            return "***";
        }
        int atIdx = destination.indexOf('@');
        if (atIdx > 1) {
            return destination.substring(0, 2) + "***" + destination.substring(atIdx);
        }
        if (destination.length() <= 4) {
            return "***";
        }
        return destination.substring(0, 3) + "****" + destination.substring(destination.length() - 2);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
