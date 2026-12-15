package com.familyfund.identity.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.security.MemberLinkedPrincipal;
import com.familyfund.identity.internal.dto.request.LoginRequest;
import com.familyfund.identity.internal.dto.request.RefreshTokenRequest;
import com.familyfund.identity.internal.dto.request.RegisterCreatorRequest;
import com.familyfund.identity.internal.dto.request.SendEmailOtpRequest;
import com.familyfund.identity.internal.dto.request.SendRegistrationOtpRequest;
import com.familyfund.identity.internal.dto.request.VerifyEmailOtpRequest;
import com.familyfund.identity.internal.dto.response.AuthTokenResponse;
import com.familyfund.identity.internal.dto.response.CreatorRegistrationResponse;
import com.familyfund.identity.internal.dto.response.SendEmailOtpResponse;
import com.familyfund.identity.internal.dto.response.SendRegistrationOtpResponse;
import com.familyfund.identity.internal.service.AuthService;
import com.familyfund.identity.internal.service.CreatorRegistrationService;
import com.familyfund.identity.internal.service.EmailOtpService;
import com.familyfund.identity.internal.service.RegistrationOtpService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication & Registration REST Controller (US-01, US-10, US-21).
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final CreatorRegistrationService creatorRegistrationService;
    private final AuthService authService;
    private final EmailOtpService emailOtpService;
    private final RegistrationOtpService registrationOtpService;

    public AuthController(CreatorRegistrationService creatorRegistrationService, AuthService authService) {
        this(creatorRegistrationService, authService, null, null);
    }

    public AuthController(
            CreatorRegistrationService creatorRegistrationService,
            AuthService authService,
            RegistrationOtpService registrationOtpService) {
        this(creatorRegistrationService, authService, null, registrationOtpService);
    }

    @Autowired
    public AuthController(
            CreatorRegistrationService creatorRegistrationService,
            AuthService authService,
            EmailOtpService emailOtpService,
            RegistrationOtpService registrationOtpService) {
        this.creatorRegistrationService = creatorRegistrationService;
        this.authService = authService;
        this.emailOtpService = emailOtpService;
        this.registrationOtpService = registrationOtpService;
    }

    /**
     * Sends a 6-digit registration verification OTP to the provided email address.
     */
    @PostMapping("/register-otp/send")
    public ResponseEntity<ApiResponse<SendEmailOtpResponse>> sendRegisterOtp(
            @Valid @RequestBody SendEmailOtpRequest request
    ) {
        SendEmailOtpResponse response = emailOtpService.sendRegistrationOtp(request.email(), request.purpose());
        String msg = ("RESEND".equals(response.deliveryMode()) || "SMTP".equals(response.deliveryMode()))
                ? "Mã OTP 6 số đã được gửi tới email " + response.email() + ". Vui lòng kiểm tra hộp thư (kể cả mục Spam)."
                : "Đã tạo mã OTP xác thực cho " + response.email() + " (chế độ dev: xem mã trong log máy chủ)";
        return ResponseEntity.ok(ApiResponse.success(response, msg));
    }

    /**
     * Verifies a 6-digit registration OTP code prior to submitting registration.
     */
    @PostMapping("/register-otp/verify")
    public ResponseEntity<ApiResponse<Void>> verifyRegisterOtp(
            @Valid @RequestBody VerifyEmailOtpRequest request
    ) {
        emailOtpService.verifyOtp(request.email(), request.otpCode(), request.purpose());
        return ResponseEntity.ok(ApiResponse.success(null, "Xác thực mã OTP email thành công"));
    }

    /**
     * Dispatches a 6-digit registration verification OTP for clan creator onboarding (#270 / FB-01).
     */
    @PostMapping("/register-creator/send-otp")
    public ResponseEntity<ApiResponse<SendRegistrationOtpResponse>> sendRegistrationOtp(
            @Valid @RequestBody SendRegistrationOtpRequest request
    ) {
        SendRegistrationOtpResponse response = registrationOtpService.sendOtp(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Đã gửi mã xác thực OTP"));
    }

    /**
     * Registers a new clan creator account and bootstraps a brand new clan and initial family tree (US-01).
     */
    @PostMapping("/register-creator")
    public ResponseEntity<ApiResponse<CreatorRegistrationResponse>> registerCreator(
            @Valid @RequestBody RegisterCreatorRequest request
    ) {
        CreatorRegistrationResponse response = creatorRegistrationService.registerCreator(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response, "Đăng ký người khởi tạo và tạo dòng họ mới thành công"));
    }

    /**
     * Authenticates user credentials and issues JWT access & refresh tokens (US-10).
     */
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthTokenResponse>> login(
            @Valid @RequestBody LoginRequest request
    ) {
        AuthTokenResponse response = authService.login(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Đăng nhập thành công"));
    }

    /**
     * Renews an expired access token using a valid refresh token (US-10).
     */
    @PostMapping("/refresh-token")
    public ResponseEntity<ApiResponse<AuthTokenResponse>> refreshToken(
            @Valid @RequestBody RefreshTokenRequest request
    ) {
        AuthTokenResponse response = authService.refreshToken(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Làm mới token thành công"));
    }

    /**
     * Invalidates active tokens by incrementing account sessionVersion (US-21).
     */
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof MemberLinkedPrincipal principal) {
            authService.logout(principal.getAccountId());
        } else if (authentication != null && authentication.getName() != null) {
            authService.logout(authentication.getName());
        }
        return ResponseEntity.ok(ApiResponse.success(null, "Đăng xuất thành công"));
    }
}
