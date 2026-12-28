package com.familyfund.finance.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.finance.internal.dto.request.ConfirmSettlementBalanceRequest;
import com.familyfund.finance.internal.dto.request.ReconcileSettlementRequest;
import com.familyfund.finance.internal.dto.request.RejectSettlementRequest;
import com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest;
import com.familyfund.finance.internal.dto.response.SettlementResponse;
import com.familyfund.finance.internal.service.SettlementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * REST Controller for managing expense receipts and settlements (US-54).
 *
 * <p>Supports both canonical {@code /api/v1/settlements} and standard {@code /api/settlements} routes.</p>
 */
@RestController
@RequestMapping({"/api/v1/settlements", "/api/settlements"})
@RequiredArgsConstructor
public class SettlementController {

    private final SettlementService settlementService;

    /**
     * API nộp ảnh hóa đơn/chứng từ thực tế, ghi nhận actual_expense_amount, đổi trạng thái sang 'Chờ đối soát'
     * và gửi thông báo cho Thủ quỹ (US-54) - Hỗ trợ Content-Type: application/json.
     */
    @PostMapping(value = "/submit-receipts", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> submitReceiptsJson(
            @Valid @RequestBody SubmitReceiptsRequest request) {
        SettlementResponse response = settlementService.submitReceipts(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response, "Nộp chứng từ quyết toán thành công"));
    }

    /**
     * API nộp ảnh hóa đơn/chứng từ thực tế, ghi nhận actual_expense_amount, đổi trạng thái sang 'Chờ đối soát'
     * và gửi thông báo cho Thủ quỹ (US-54) - Hỗ trợ Content-Type: multipart/form-data.
     */
    @PostMapping(value = "/submit-receipts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> submitReceiptsMultipart(
            @RequestParam("advanceVoucherId") String advanceVoucherId,
            @RequestParam("actualExpenseAmount") BigDecimal actualExpenseAmount,
            @RequestParam(value = "expenseNotes", required = false) String expenseNotes,
            @RequestParam(value = "invoiceAttachmentUrl", required = false) String invoiceAttachmentUrl,
            @RequestPart(value = "files", required = false) List<MultipartFile> files,
            @RequestPart(value = "file", required = false) MultipartFile file,
            MultipartHttpServletRequest multipartRequest) {

        List<MultipartFile> allFiles = new ArrayList<>();
        if (files != null && !files.isEmpty()) {
            allFiles.addAll(files);
        }
        if (file != null && !file.isEmpty()) {
            allFiles.add(file);
        }
        if (allFiles.isEmpty() && multipartRequest != null) {
            multipartRequest.getFileMap().values().forEach(f -> {
                if (f != null && !f.isEmpty()) {
                    allFiles.add(f);
                }
            });
        }

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                advanceVoucherId,
                actualExpenseAmount,
                expenseNotes,
                invoiceAttachmentUrl,
                allFiles
        );

        SettlementResponse response = settlementService.submitReceipts(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response, "Nộp chứng từ quyết toán thành công"));
    }

    /**
     * API đối soát chứng từ thực chi: duyệt từng chứng từ hợp lệ, tính chênh lệch (thực chi - tạm ứng),
     * tự động sinh EXPENSE_SETTLEMENT_VOUCHER và cập nhật trạng thái đã tất toán (US-12).
     */
    @PostMapping("/reconcile")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> reconcileSettlement(
            @Valid @RequestBody ReconcileSettlementRequest request) {
        SettlementResponse response = settlementService.reconcileSettlement(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Đối soát và duyệt quyết toán thành công"));
    }

    /**
     * API đối soát chứng từ chi theo mã phiếu (hỗ trợ cả advanceVoucherId và settlementVoucherId) (US-12).
     */
    @PostMapping("/{id}/reconcile")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> reconcileSettlementById(
            @PathVariable("id") String id,
            @Valid @RequestBody(required = false) ReconcileSettlementRequest request) {
        ReconcileSettlementRequest effectiveRequest = new ReconcileSettlementRequest(
                (request != null && request.advanceVoucherId() != null && !request.advanceVoucherId().isBlank())
                        ? request.advanceVoucherId() : id,
                request != null ? request.actualExpenseAmount() : null,
                request != null ? request.expenseNotes() : null
        );
        SettlementResponse response = settlementService.reconcileSettlement(effectiveRequest);
        return ResponseEntity.ok(ApiResponse.success(response, "Đối soát và duyệt quyết toán thành công"));
    }

    /**
     * Alias phê duyệt đối soát quyết toán (US-12).
     */
    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> approveSettlementById(
            @PathVariable("id") String id,
            @Valid @RequestBody(required = false) ReconcileSettlementRequest request) {
        return reconcileSettlementById(id, request);
    }

    /**
     * API từ chối chứng từ chi: đổi status sang 'NeedsExplanation', lưu lý do từ chối,
     * bật cờ chặn khóa sổ sự kiện và gửi thông báo yêu cầu nộp lại minh chứng hoặc hoàn ứng (US-55).
     */
    @PostMapping("/reject")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> rejectSettlement(
            @Valid @RequestBody RejectSettlementRequest request) {
        SettlementResponse response = settlementService.rejectSettlement(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Từ chối chứng từ quyết toán thành công"));
    }

    /**
     * API từ chối chứng từ chi theo mã phiếu (US-55).
     */
    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> rejectSettlementById(
            @PathVariable("id") String id,
            @Valid @RequestBody RejectSettlementRequest request) {
        RejectSettlementRequest effectiveRequest = new RejectSettlementRequest(
                (request != null && request.advanceVoucherId() != null && !request.advanceVoucherId().isBlank())
                        ? request.advanceVoucherId() : id,
                request != null ? request.rejectionReason() : ""
        );
        SettlementResponse response = settlementService.rejectSettlement(effectiveRequest);
        return ResponseEntity.ok(ApiResponse.success(response, "Từ chối chứng từ quyết toán thành công"));
    }

    /**
     * API xác nhận đã nhận lại tiền thừa (hoàn ứng) hoặc đã chi bù tiền thiếu,
     * đóng khoản tạm ứng sang 'Settled' (Đã tất toán) (US-56).
     */
    @PostMapping("/confirm-balance")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> confirmSettlementBalance(
            @Valid @RequestBody ConfirmSettlementBalanceRequest request) {
        SettlementResponse response = settlementService.confirmSettlementBalance(request);
        return ResponseEntity.ok(ApiResponse.success(response, "Xác nhận chênh lệch và hoàn tất tất toán thành công"));
    }

    /**
     * API xác nhận đã nhận lại tiền thừa (hoàn ứng) hoặc đã chi bù tiền thiếu theo mã phiếu (US-56).
     */
    @PostMapping({"/{id}/confirm-balance", "/{id}/settle"})
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> confirmSettlementBalanceById(
            @PathVariable("id") String id,
            @Valid @RequestBody(required = false) ConfirmSettlementBalanceRequest request) {
        ConfirmSettlementBalanceRequest effectiveRequest = new ConfirmSettlementBalanceRequest(
                (request != null && request.advanceVoucherId() != null && !request.advanceVoucherId().isBlank())
                        ? request.advanceVoucherId() : id,
                request != null ? request.amount() : null,
                request != null ? request.paymentMethod() : null,
                request != null ? request.notes() : null
        );
        SettlementResponse response = settlementService.confirmSettlementBalance(effectiveRequest);
        return ResponseEntity.ok(ApiResponse.success(response, "Xác nhận chênh lệch và hoàn tất tất toán thành công"));
    }

    /**
     * Tra cứu chi tiết phiếu quyết toán theo settlementVoucherId.
     */
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> getSettlementById(@PathVariable("id") String id) {
        SettlementResponse response = settlementService.getSettlementById(id);
        return ResponseEntity.ok(ApiResponse.success(response, "Tra cứu phiếu quyết toán thành công"));
    }

    @GetMapping("/{id}/receipts/{fileName}")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<InputStreamResource> downloadReceipt(
            @PathVariable("id") String id, @PathVariable("fileName") String fileName) {
        SettlementService.ReceiptDownload receipt = settlementService.downloadReceipt(id, fileName);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(receipt.mimeType()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(new InputStreamResource(receipt.stream()));
    }

    /**
     * Tra cứu phiếu quyết toán gắn với phiếu tạm ứng advanceVoucherId.
     */
    @GetMapping("/by-advance/{advanceVoucherId}")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'ADMIN', 'MEMBER')")
    public ResponseEntity<ApiResponse<SettlementResponse>> getSettlementByAdvanceVoucherId(
            @PathVariable("advanceVoucherId") String advanceVoucherId) {
        SettlementResponse response = settlementService.getSettlementByAdvanceVoucherId(advanceVoucherId);
        return ResponseEntity.ok(ApiResponse.success(response, "Tra cứu phiếu quyết toán thành công"));
    }
}
