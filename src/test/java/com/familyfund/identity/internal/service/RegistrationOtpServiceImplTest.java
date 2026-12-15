package com.familyfund.identity.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.identity.internal.dto.request.SendRegistrationOtpRequest;
import com.familyfund.identity.internal.dto.response.SendRegistrationOtpResponse;
import com.familyfund.identity.internal.notification.RegistrationOtpSender;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Timestamp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class RegistrationOtpServiceImplTest {

    @Mock
    private JdbcClient jdbcClient;

    @Mock
    private UserAccountRepository userAccountRepository;

    @Mock
    private RegistrationOtpSender otpSender;

    private RegistrationOtpServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RegistrationOtpServiceImpl(jdbcClient, userAccountRepository, otpSender);
    }

    @Test
    @DisplayName("#270: sendOtp rejects already-registered phone number")
    void sendOtp_duplicatePhone_throwsBadRequest() {
        when(userAccountRepository.existsByPhoneNumber("0901234567")).thenReturn(true);

        assertThrows(BadRequestException.class, () ->
                service.sendOtp(new SendRegistrationOtpRequest("0901234567", "PHONE")));
        verifyNoInteractions(otpSender);
    }

    @Test
    @DisplayName("#270: sendOtp generates 6-digit OTP, inserts challenge, and calls sender")
    void sendOtp_validPhone_createsChallengeAndDispatches() {
        when(userAccountRepository.existsByPhoneNumber("0909888777")).thenReturn(false);

        JdbcClient.StatementSpec countSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<Integer> countQuery = mock(JdbcClient.MappedQuerySpec.class);
        JdbcClient.StatementSpec insertSpec = mock(JdbcClient.StatementSpec.class);

        when(jdbcClient.sql(contains("SELECT COUNT(*)"))).thenReturn(countSpec);
        when(countSpec.param(eq("dest"), eq("0909888777"))).thenReturn(countSpec);
        when(countSpec.param(eq("windowStart"), any(Timestamp.class))).thenReturn(countSpec);
        when(countSpec.query(Integer.class)).thenReturn(countQuery);
        when(countQuery.single()).thenReturn(0);

        when(jdbcClient.sql(contains("INSERT INTO registration_otp_challenges"))).thenReturn(insertSpec);
        when(insertSpec.param(anyString(), any())).thenReturn(insertSpec);
        when(insertSpec.update()).thenReturn(1);

        SendRegistrationOtpResponse response =
                service.sendOtp(new SendRegistrationOtpRequest("0909888777", "PHONE"));

        assertNotNull(response.challengeId());
        assertEquals("PHONE", response.channel());
        assertEquals(300, response.expiresInSeconds());
        assertNotNull(response.debugOtp());
        assertEquals(6, response.debugOtp().length());
        verify(otpSender).sendOtp("0909888777", "PHONE", response.debugOtp());
    }

    @Test
    @DisplayName("#270: verifyAndConsume rejects missing challenge or OTP code")
    void verifyAndConsume_missingCode_throwsBadRequest() {
        assertThrows(BadRequestException.class, () ->
                service.verifyAndConsume(null, "0909888777", null, ""));
    }
}
