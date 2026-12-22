package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.internal.dto.request.GenerateVietQrRequest;
import com.familyfund.contribution.internal.dto.request.ReconcileContributionRequest;
import com.familyfund.contribution.internal.dto.request.VietQrWebhookPayload;
import com.familyfund.contribution.internal.dto.response.VietQrResponse;
import com.familyfund.contribution.internal.dto.response.WebhookPaymentResultResponse;
import com.familyfund.contribution.internal.dto.response.ElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.response.UnreconciledContributionResponse;
import com.familyfund.contribution.internal.service.VietQrService;
import com.familyfund.core.dto.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import tools.jackson.databind.ObjectMapper;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * REST Controller for VietQR online payment generation and payment webhook ingestion (US-53 Task #186).
 */
@RestController
@RequiredArgsConstructor
public class VietQrController {

    private static final long WEBHOOK_MAX_CLOCK_SKEW_SECONDS = 300;

    private final VietQrService vietQrService;
    private final ObjectMapper objectMapper;

    @Value("${app.vietqr.webhook-secret:}")
    private String webhookSecret;

    @Value("${app.vietqr.sepay-api-key:}")
    private String sepayApiKey;

    /**
     * Generate dynamic VietQR code with standardized transfer description (Task #186).
     */
    @PostMapping({"/api/v1/contributions/vietqr/generate", "/api/contributions/vietqr/generate"})
    @PreAuthorize("hasAnyRole('MEMBER', 'BRANCH_HEAD', 'CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<VietQrResponse>> generateVietQr(
            @Valid @RequestBody GenerateVietQrRequest request) {
        VietQrResponse response = vietQrService.generateVietQr(request);
        return ResponseEntity.ok(ApiResponse.success(response, "VietQR dynamic payment code generated successfully"));
    }

    @GetMapping("/api/v1/contributions/vietqr/payments/{paymentId}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<ElectronicReceiptResponse>> paymentReceipt(@PathVariable String paymentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(vietQrService.getPaymentReceipt(paymentId)));
    }

    @GetMapping("/api/v1/contributions/vietqr/pending")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<UnreconciledContributionResponse>> pendingPayments(@RequestParam String eventId) {
        return ApiResponse.success(vietQrService.getPendingPayments(eventId));
    }

    @PutMapping("/api/v1/contributions/vietqr/payments/{paymentId}/confirm")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ElectronicReceiptResponse> confirmPayment(@PathVariable String paymentId,
            @Valid @RequestBody ReconcileContributionRequest request) {
        return ApiResponse.success(vietQrService.confirmPayment(paymentId, request));
    }

    @PostMapping(value = "/api/v1/contributions/vietqr/payments/{paymentId}/proof", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Map<String, String>> uploadTransferProof(
            @PathVariable String paymentId,
            @RequestParam("file") MultipartFile file) {
        return ApiResponse.success(vietQrService.uploadTransferProof(paymentId, file), "Đã tải lên ảnh sao kê đối soát");
    }

    /**
     * Inbound payment webhook to automatically record bank transfer contribution and issue receipt (Task #186).
     */
    @PostMapping({"/api/v1/contributions/vietqr/webhook", "/api/contributions/vietqr/webhook"})
    public ResponseEntity<ApiResponse<WebhookPaymentResultResponse>> receivePaymentWebhook(
            @RequestHeader(name = "X-VietQR-Timestamp", required = false) String timestamp,
            @RequestHeader(name = "X-VietQR-Signature", required = false) String signature,
            @RequestHeader(name = "X-SePay-Timestamp", required = false) String sepayTimestamp,
            @RequestHeader(name = "X-SePay-Signature", required = false) String sepaySignature,
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @RequestBody byte[] body) {
        boolean hasHmacSecret = webhookSecret != null && !webhookSecret.isBlank();
        boolean hasApiKey = sepayApiKey != null && !sepayApiKey.isBlank();
        if (!hasHmacSecret && !hasApiKey) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        boolean valid;
        if (authorization != null) {
            valid = hasApiKey && MessageDigest.isEqual(
                    ("Apikey " + sepayApiKey).getBytes(StandardCharsets.UTF_8),
                    authorization.getBytes(StandardCharsets.UTF_8));
        } else {
            String signedTimestamp = sepayTimestamp != null ? sepayTimestamp : timestamp;
            String signedValue = sepaySignature != null ? sepaySignature : signature;
            valid = hasHmacSecret && validSignature(signedTimestamp, signedValue, body);
        }
        if (!valid) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        VietQrWebhookPayload payload;
        try {
            payload = objectMapper.readValue(body, VietQrWebhookPayload.class);
        } catch (tools.jackson.core.JacksonException ex) {
            return ResponseEntity.badRequest().build();
        }
        WebhookPaymentResultResponse response = vietQrService.processPaymentWebhook(payload);
        return ResponseEntity.ok(ApiResponse.success(response, response.message()));
    }

    private boolean validSignature(String timestamp, String signature, byte[] body) {
        if (signature != null && signature.startsWith("sha256=")) {
            signature = signature.substring("sha256=".length());
        }
        if (timestamp == null || !timestamp.matches("[0-9]{1,12}")
                || signature == null || !signature.matches("[A-Fa-f0-9]{64}")) {
            return false;
        }
        long now = Instant.now().getEpochSecond();
        long sentAt = Long.parseLong(timestamp);
        if (sentAt < now - WEBHOOK_MAX_CLOCK_SKEW_SECONDS || sentAt > now + WEBHOOK_MAX_CLOCK_SKEW_SECONDS) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.US_ASCII));
            return MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Không thể xác minh chữ ký VietQR", ex);
        }
    }
}
