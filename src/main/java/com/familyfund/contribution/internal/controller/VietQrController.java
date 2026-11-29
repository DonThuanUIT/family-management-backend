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
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * REST Controller for VietQR online payment generation and payment webhook ingestion (US-53 Task #186).
 */
@RestController
@RequiredArgsConstructor
public class VietQrController {

    private final VietQrService vietQrService;

    @Value("${app.vietqr.webhook-secret:}")
    private String webhookSecret;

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
    public ResponseEntity<ApiResponse<ElectronicReceiptResponse>> paymentReceipt(@PathVariable String paymentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(vietQrService.getPaymentReceipt(paymentId)));
    }

    @GetMapping("/api/v1/contributions/vietqr/pending")
    public ApiResponse<List<UnreconciledContributionResponse>> pendingPayments(@RequestParam String eventId) {
        return ApiResponse.success(vietQrService.getPendingPayments(eventId));
    }

    @PutMapping("/api/v1/contributions/vietqr/payments/{paymentId}/confirm")
    public ApiResponse<ElectronicReceiptResponse> confirmPayment(@PathVariable String paymentId,
            @Valid @RequestBody ReconcileContributionRequest request) {
        return ApiResponse.success(vietQrService.confirmPayment(paymentId, request));
    }

    /**
     * Inbound payment webhook to automatically record bank transfer contribution and issue receipt (Task #186).
     */
    @PostMapping({"/api/v1/contributions/vietqr/webhook", "/api/contributions/vietqr/webhook"})
    public ResponseEntity<ApiResponse<WebhookPaymentResultResponse>> receivePaymentWebhook(
            @RequestHeader(name = "X-VietQR-Webhook-Secret", required = false) String credential,
            @RequestBody VietQrWebhookPayload payload) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (credential == null || !MessageDigest.isEqual(
                webhookSecret.getBytes(StandardCharsets.UTF_8), credential.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        WebhookPaymentResultResponse response = vietQrService.processPaymentWebhook(payload);
        return ResponseEntity.ok(ApiResponse.success(response, response.message()));
    }
}
