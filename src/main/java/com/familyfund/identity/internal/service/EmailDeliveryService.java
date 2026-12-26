package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Production email delivery service supporting Resend HTTP API (primary)
 * and SMTP MIME multipart HTML/plain-text (fallback).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailDeliveryService {

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final ObjectProvider<JavaMailSender> mailSenderProvider;

    @Value("${app.mail.provider:auto}")
    private String mailProvider = "auto";

    @Value("${app.mail.from:Gia Toc Viet Nam <onboarding@resend.dev>}")
    private String mailFrom = "Gia Toc Viet Nam <onboarding@resend.dev>";

    @Value("${app.mail.resend.api-key:}")
    private String resendApiKey = "";

    @Value("${app.mail.resend.endpoint:https://api.resend.com/emails}")
    private String resendEndpoint = "https://api.resend.com/emails";

    @Value("${spring.mail.host:}")
    private String smtpHost = "";

    @Value("${app.mail.allow-log-fallback:true}")
    private boolean allowLogFallback = true;

    public String sendRegistrationOtpEmail(String recipientEmail, String otpCode, long ttlMinutes, String purpose) {
        boolean english = "en".equalsIgnoreCase(LocaleContextHolder.getLocale().getLanguage());
        String subject = english
                ? "[Gia Toc Viet Nam] Account Registration OTP Verification Code"
                : "[Gia Tộc Việt Nam] Mã OTP xác thực đăng ký tài khoản";
        String textBody = buildPlainTextBody(otpCode, ttlMinutes, english);
        String htmlBody = buildHtmlBody(otpCode, ttlMinutes, english);

        String mode = mailProvider == null ? "auto" : mailProvider.trim().toLowerCase();
        boolean hasResend = resendApiKey != null && !resendApiKey.isBlank();
        boolean hasSmtp = smtpHost != null && !smtpHost.isBlank() && mailSenderProvider.getIfAvailable() != null;

        if ("resend".equals(mode) || ("auto".equals(mode) && hasResend)) {
            if (!hasResend) {
                throw new BadRequestException("Thiếu cấu hình RESEND_API_KEY để gửi email OTP.");
            }
            sendViaResend(recipientEmail, subject, htmlBody, textBody);
            return "RESEND";
        }

        if ("smtp".equals(mode) || ("auto".equals(mode) && hasSmtp)) {
            JavaMailSender sender = mailSenderProvider.getIfAvailable();
            if (sender == null || smtpHost == null || smtpHost.isBlank()) {
                throw new BadRequestException("Thiếu cấu hình SMTP (MAIL_HOST) để gửi email OTP.");
            }
            sendViaSmtp(sender, recipientEmail, subject, htmlBody, textBody);
            return "SMTP";
        }

        if (!allowLogFallback) {
            log.error("Email OTP delivery blocked: neither RESEND_API_KEY nor SMTP MAIL_HOST is configured and allow-log-fallback=false");
            throw new BadRequestException(
                    "Hệ thống gửi email chưa được cấu hình cho môi trường vận hành. Vui lòng liên hệ quản trị viên."
            );
        }

        log.warn("[DEV-EMAIL-OTP] Chưa cấu hình RESEND_API_KEY / MAIL_HOST. Mã OTP cho {} ({}) là: {}",
                recipientEmail, purpose, otpCode);
        return "LOG_ONLY";
    }

    private void sendViaResend(String recipientEmail, String subject, String htmlBody, String textBody) {
        try {
            String json = "{"
                    + "\"from\":" + jsonQuote(mailFrom) + ","
                    + "\"to\":[" + jsonQuote(recipientEmail) + "],"
                    + "\"subject\":" + jsonQuote(subject) + ","
                    + "\"html\":" + jsonQuote(htmlBody) + ","
                    + "\"text\":" + jsonQuote(textBody)
                    + "}";
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(resendEndpoint))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + resendApiKey.trim())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.error("Resend API returned HTTP {} for recipient {}: {}",
                        response.statusCode(), recipientEmail, response.body());
                throw new BadRequestException(
                        "Dịch vụ gửi email Resend từ chối yêu cầu (HTTP " + response.statusCode()
                                + "). Vui lòng kiểm tra cấu hình MAIL_FROM và RESEND_API_KEY."
                );
            }
            log.info("Sent registration OTP email via Resend to {}", recipientEmail);
        } catch (BadRequestException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Failed to send OTP email via Resend to {}: {}", recipientEmail, ex.getMessage());
            throw new BadRequestException("Không thể kết nối dịch vụ gửi email Resend. Vui lòng thử lại sau.");
        }
    }

    private void sendViaSmtp(JavaMailSender sender, String recipientEmail, String subject, String htmlBody, String textBody) {
        try {
            MimeMessage mimeMessage = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, StandardCharsets.UTF_8.name());
            helper.setFrom(mailFrom);
            helper.setTo(recipientEmail);
            helper.setSubject(subject);
            helper.setText(textBody, htmlBody);
            sender.send(mimeMessage);
            log.info("Sent registration OTP email via SMTP to {}", recipientEmail);
        } catch (Exception ex) {
            log.error("Failed to send OTP email via SMTP to {}: {}", recipientEmail, ex.getMessage());
            throw new BadRequestException("Không thể gửi email OTP qua SMTP lúc này. Vui lòng kiểm tra cấu hình hoặc thử lại sau.");
        }
    }

    private static String jsonQuote(String value) {
        String s = value == null ? "" : value;
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String buildPlainTextBody(String otpCode, long ttlMinutes, boolean english) {
        if (english) {
            return "Hello,\n\n"
                    + "Your OTP code to verify your email for Gia Toc Viet Nam account registration is: " + otpCode + "\n"
                    + "This code expires in " + ttlMinutes + " minutes. Never share this code with anyone.\n\n"
                    + "If you did not request this, please ignore this email.\n\n"
                    + "Best regards,\nGenealogy & Clan Fund Management System";
        }
        return "Xin chào,\n\n"
                + "Mã OTP xác thực email đăng ký tài khoản Gia Tộc Việt Nam của bạn là: " + otpCode + "\n"
                + "Mã có hiệu lực trong " + ttlMinutes + " phút. Tuyệt đối không chia sẻ mã này cho bất kỳ ai.\n\n"
                + "Nếu bạn không thực hiện yêu cầu này, vui lòng bỏ qua email.\n\n"
                + "Trân trọng,\nHệ thống Quản trị Gia Phả & Quỹ Dòng Họ";
    }

    private static String buildHtmlBody(String otpCode, long ttlMinutes, boolean english) {
        if (english) {
            return """
                    <!DOCTYPE html>
                    <html lang="en">
                    <body style="margin:0;padding:24px;background-color:#FAF9F6;font-family:'Segoe UI',Arial,sans-serif;color:#1C1C1A;">
                      <div style="max-width:520px;margin:0 auto;background:#FFFFFF;border:1px solid #E6DED5;border-radius:14px;overflow:hidden;">
                        <div style="background:#8B1E1E;padding:20px 24px;color:#FFFFFF;">
                          <div style="font-size:12px;letter-spacing:1px;text-transform:uppercase;color:#F3D9A4;font-weight:600;">Gia Toc Viet Nam</div>
                          <h1 style="margin:6px 0 0;font-size:20px;font-weight:700;">Verify Your Registration Email</h1>
                        </div>
                        <div style="padding:24px;">
                          <p style="margin:0 0 14px;font-size:14px;line-height:1.6;">Hello,</p>
                          <p style="margin:0 0 18px;font-size:14px;line-height:1.6;">
                            Please enter the 6-digit OTP code below to complete email verification for your account registration:
                          </p>
                          <div style="text-align:center;margin:20px 0;">
                            <div style="display:inline-block;padding:14px 28px;background:#FDF7F2;border:1.5px dashed #8B1E1E;border-radius:12px;font-size:30px;font-weight:800;letter-spacing:8px;color:#8B1E1E;font-family:Consolas,'Courier New',monospace;">
                              %s
                            </div>
                          </div>
                          <p style="margin:0 0 10px;font-size:13px;color:#54433E;line-height:1.55;">
                            • This code expires in <strong>%d minutes</strong>.<br/>
                            • Never <strong>share</strong> this code with anyone.<br/>
                            • If you did not request registration, please ignore this email.
                          </p>
                        </div>
                        <div style="padding:14px 24px;background:#F7F3EE;border-top:1px solid #EAE2D9;font-size:12px;color:#6E5D57;text-align:center;">
                          Genealogy &amp; Clan Fund Management System — Automated email, please do not reply.
                        </div>
                      </div>
                    </body>
                    </html>
                    """.formatted(otpCode, ttlMinutes);
        }
        return """
                <!DOCTYPE html>
                <html lang="vi">
                <body style="margin:0;padding:24px;background-color:#FAF9F6;font-family:'Segoe UI',Arial,sans-serif;color:#1C1C1A;">
                  <div style="max-width:520px;margin:0 auto;background:#FFFFFF;border:1px solid #E6DED5;border-radius:14px;overflow:hidden;">
                    <div style="background:#8B1E1E;padding:20px 24px;color:#FFFFFF;">
                      <div style="font-size:12px;letter-spacing:1px;text-transform:uppercase;color:#F3D9A4;font-weight:600;">Gia Tộc Việt Nam</div>
                      <h1 style="margin:6px 0 0;font-size:20px;font-weight:700;">Xác Thực Email Đăng Ký Tài Khoản</h1>
                    </div>
                    <div style="padding:24px;">
                      <p style="margin:0 0 14px;font-size:14px;line-height:1.6;">Xin chào,</p>
                      <p style="margin:0 0 18px;font-size:14px;line-height:1.6;">
                        Vui lòng nhập mã OTP 6 chữ số bên dưới để hoàn tất xác thực địa chỉ email đăng ký tài khoản của bạn:
                      </p>
                      <div style="text-align:center;margin:20px 0;">
                        <div style="display:inline-block;padding:14px 28px;background:#FDF7F2;border:1.5px dashed #8B1E1E;border-radius:12px;font-size:30px;font-weight:800;letter-spacing:8px;color:#8B1E1E;font-family:Consolas,'Courier New',monospace;">
                          %s
                        </div>
                      </div>
                      <p style="margin:0 0 10px;font-size:13px;color:#54433E;line-height:1.55;">
                        • Mã có hiệu lực trong <strong>%d phút</strong>.<br/>
                        • Tuyệt đối <strong>không chia sẻ</strong> mã này cho bất kỳ ai.<br/>
                        • Nếu bạn không yêu cầu đăng ký, hãy bỏ qua email này.
                      </p>
                    </div>
                    <div style="padding:14px 24px;background:#F7F3EE;border-top:1px solid #EAE2D9;font-size:12px;color:#6E5D57;text-align:center;">
                      Hệ thống Quản trị Gia Phả &amp; Quỹ Dòng Họ — Email tự động, vui lòng không trả lời.
                    </div>
                  </div>
                </body>
                </html>
                """.formatted(otpCode, ttlMinutes);
    }
}
