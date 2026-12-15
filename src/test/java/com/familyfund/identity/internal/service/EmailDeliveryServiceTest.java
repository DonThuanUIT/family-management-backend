package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class EmailDeliveryServiceTest {

    @Mock
    private ObjectProvider<JavaMailSender> mailSenderProvider;

    @Test
    @DisplayName("Fails fast in production when allowLogFallback=false and no mail provider is configured")
    void sendRegistrationOtpEmail_ProductionFailFast_Throws() {
        EmailDeliveryService service = new EmailDeliveryService(mailSenderProvider);
        ReflectionTestUtils.setField(service, "mailProvider", "auto");
        ReflectionTestUtils.setField(service, "resendApiKey", "");
        ReflectionTestUtils.setField(service, "smtpHost", "");
        ReflectionTestUtils.setField(service, "allowLogFallback", false);

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> service.sendRegistrationOtpEmail("user@example.com", "123456", 5, "REGISTER_CREATOR"));
        assertTrue(ex.getMessage().contains("chưa được cấu hình"));
    }

    @Test
    @DisplayName("Falls back to LOG_ONLY in local dev when allowLogFallback=true")
    void sendRegistrationOtpEmail_DevLogFallback_ReturnsLogOnly() {
        EmailDeliveryService service = new EmailDeliveryService(mailSenderProvider);
        ReflectionTestUtils.setField(service, "mailProvider", "auto");
        ReflectionTestUtils.setField(service, "resendApiKey", "");
        ReflectionTestUtils.setField(service, "smtpHost", "");
        ReflectionTestUtils.setField(service, "allowLogFallback", true);

        String mode = service.sendRegistrationOtpEmail("user@example.com", "123456", 5, "REGISTER_CREATOR");
        assertEquals("LOG_ONLY", mode);
    }

    @Test
    @DisplayName("Rejects explicit resend mode when RESEND_API_KEY is missing")
    void sendRegistrationOtpEmail_ExplicitResendWithoutKey_Throws() {
        EmailDeliveryService service = new EmailDeliveryService(mailSenderProvider);
        ReflectionTestUtils.setField(service, "mailProvider", "resend");
        ReflectionTestUtils.setField(service, "resendApiKey", "");

        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> service.sendRegistrationOtpEmail("user@example.com", "123456", 5, "REGISTER_CREATOR"));
        assertTrue(ex.getMessage().contains("RESEND_API_KEY"));
    }
}
