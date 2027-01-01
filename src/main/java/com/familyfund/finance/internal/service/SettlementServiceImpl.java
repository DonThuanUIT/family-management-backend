package com.familyfund.finance.internal.service;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.storage.MediaException;
import com.familyfund.core.storage.MediaFileValidator;
import com.familyfund.core.storage.StorageRegistry;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.event.api.dto.EventTaskSummaryDto;
import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import com.familyfund.finance.internal.dto.request.ConfirmSettlementBalanceRequest;
import com.familyfund.finance.internal.dto.request.ReconcileSettlementRequest;
import com.familyfund.finance.internal.dto.request.RejectSettlementRequest;
import com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest;
import com.familyfund.finance.internal.dto.response.SettlementResponse;
import com.familyfund.finance.internal.entity.AdvanceVoucher;
import com.familyfund.finance.internal.entity.ExpenseSettlementVoucher;
import com.familyfund.finance.internal.repository.AdvanceVoucherRepository;
import com.familyfund.finance.internal.repository.ExpenseSettlementVoucherRepository;
import com.familyfund.finance.internal.util.SettlementVoucherIdGenerator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.api.dto.AccountSummaryDto;
import com.familyfund.notification.api.NotificationCategory;
import com.familyfund.notification.api.NotificationCommand;
import com.familyfund.notification.api.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.net.URI;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Implementation of {@link SettlementService} managing expense receipts and settlements (US-54).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SettlementServiceImpl implements SettlementService {

    public static final String RECEIPT_BUCKET = "CHUNG_TU_CHI";

    private final AdvanceVoucherRepository advanceVoucherRepository;
    private final ExpenseSettlementVoucherRepository expenseSettlementVoucherRepository;
    private final SettlementVoucherIdGenerator settlementVoucherIdGenerator;
    private final EventQueryService eventQueryService;
    private final GenealogyQueryService genealogyQueryService;
    private final IdentityRoleCommandService identityRoleCommandService;
    private final NotificationService notificationService;
    private final CurrentUserProvider currentUserProvider;
    private final StorageRegistry storageRegistry;
    private final MediaFileValidator mediaFileValidator;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SettlementResponse submitReceipts(SubmitReceiptsRequest request) {
        if (request.actualExpenseAmount() == null || request.actualExpenseAmount().signum() < 0) {
            throw new BusinessRuleException("Số tiền thực chi phải lớn hơn hoặc bằng 0");
        }
        String clanId = TenantContext.getClanId();

        // 1. Kiểm tra sự tồn tại của phiếu tạm ứng
        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(request.advanceVoucherId())
                .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", request.advanceVoucherId()));

        if (clanId != null && !clanId.isBlank() && voucher.getClanId() != null && !clanId.equals(voucher.getClanId())) {
            throw new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", request.advanceVoucherId());
        }
        String effectiveClanId = voucher.getClanId() != null ? voucher.getClanId() : clanId;

        // 2. Kiểm tra thông tin hạng mục công việc và trạng thái sự kiện
        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId())
                .orElseThrow(() -> new ResourceNotFoundException("Hạng mục công việc", "taskId", voucher.getTaskId()));

        if (eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Không thể nộp chứng từ quyết toán cho sự kiện đã đóng (Closed)");
        }

        // 3. Phân quyền: Người nhận tạm ứng, Ban tổ chức sự kiện, Trưởng tộc hoặc Admin
        validateSubmitAuthorization(voucher, task.eventId());

        // 4. Kiểm tra trạng thái phiếu tạm ứng hợp lệ để nộp chứng từ
        validateAdvanceVoucherStatusForSubmission(voucher);

        Optional<ExpenseSettlementVoucher> existingSettlement =
                expenseSettlementVoucherRepository.findByAdvanceVoucherId(voucher.getAdvanceVoucherId());
        existingSettlement.ifPresent(existing -> {
            if (existing.getStatus() == ExpenseSettlementStatus.Valid
                    || existing.getStatus() == ExpenseSettlementStatus.Settled) {
                throw new BusinessRuleException("Phiếu quyết toán đã được duyệt, không thể cập nhật chứng từ");
            }
        });

        // 5. Upload ảnh hóa đơn/chứng từ vào CHUNG_TU_CHI (nếu có tệp đính kèm)
        boolean isResubmission = existingSettlement
                .filter(existing -> existing.getStatus() == ExpenseSettlementStatus.NeedsExplanation)
                .isPresent();
        String attachmentLinks = request.invoiceAttachmentUrl();
        if (isResubmission) {
            List<String> previousLinks = receiptReferences(existingSettlement.orElseThrow().getInvoiceAttachmentUrl());
            attachmentLinks = String.join(", ", receiptReferences(attachmentLinks).stream()
                    .filter(link -> !previousLinks.contains(link) && isWebReceiptLink(link))
                    .toList());
            boolean hasNewFile = request.files() != null && request.files().stream()
                    .anyMatch(file -> file != null && !file.isEmpty());
            if (!hasNewFile && attachmentLinks.isBlank()) {
                throw new BusinessRuleException("Vui lòng đính kèm chứng từ mới trước khi gửi lại");
            }
        }
        String finalInvoiceAttachmentUrl =
                processReceiptUploads(request.files(), attachmentLinks, effectiveClanId, voucher.getAdvanceVoucherId());

        // 6. Tính toán số tiền chênh lệch (actual - advance)
        // >0: Chi thêm (dòng họ bù thêm); <0: Hoàn trả (thành viên hoàn tiền thừa); =0: Khớp đúng
        BigDecimal actualExpenseAmount = request.actualExpenseAmount();
        BigDecimal differenceAmount = actualExpenseAmount.subtract(voucher.getAdvanceAmount());

        // 7. Tạo mới hoặc cập nhật phiếu quyết toán (expense_settlement_vouchers)
        String currentAccountId = currentUserProvider.currentAccountId().orElse("SYSTEM");
        ExpenseSettlementVoucher settlement = existingSettlement
                .map(existing -> {
                    existing.setActualExpenseAmount(actualExpenseAmount);
                    existing.setDifferenceAmount(differenceAmount);
                    existing.setExpenseNotes(request.expenseNotes() != null ? request.expenseNotes().trim() : null);
                    if (finalInvoiceAttachmentUrl != null && !finalInvoiceAttachmentUrl.isBlank()) {
                        existing.setInvoiceAttachmentUrl(finalInvoiceAttachmentUrl);
                    }
                    existing.setSubmittedByAccountId(currentAccountId);
                    existing.setStatus(ExpenseSettlementStatus.ChoDoiSoat);
                    existing.setRejectionReason(null);
                    existing.setUpdatedAt(Instant.now());
                    return existing;
                })
                .orElseGet(() -> ExpenseSettlementVoucher.builder()
                        .settlementVoucherId(generateUniqueSettlementVoucherId())
                        .advanceVoucherId(voucher.getAdvanceVoucherId())
                        .clanId(effectiveClanId)
                        .actualExpenseAmount(actualExpenseAmount)
                        .differenceAmount(differenceAmount)
                        .invoiceAttachmentUrl(finalInvoiceAttachmentUrl)
                        .expenseNotes(request.expenseNotes() != null ? request.expenseNotes().trim() : null)
                        .submittedByAccountId(currentAccountId)
                        .status(ExpenseSettlementStatus.ChoDoiSoat)
                        .build());

        ExpenseSettlementVoucher savedSettlement = expenseSettlementVoucherRepository.save(settlement);

        // 8. Đổi trạng thái phiếu tạm ứng sang 'ChoDoiSoat' (Chờ đối soát)
        voucher.setStatus(AdvanceVoucherStatus.ChoDoiSoat);
        voucher.setUpdatedAt(Instant.now());
        AdvanceVoucher updatedVoucher = advanceVoucherRepository.save(voucher);

        log.info("US-54: Đã nộp chứng từ quyết toán {} cho phiếu tạm ứng {} (thực chi: {}, chênh lệch: {}), trạng thái: ChoDoiSoat",
                savedSettlement.getSettlementVoucherId(), updatedVoucher.getAdvanceVoucherId(),
                actualExpenseAmount, differenceAmount);

        // 9. Gửi thông báo tới Thủ quỹ sự kiện (Category Finance)
        notifyTreasurerOnReceiptsSubmitted(updatedVoucher, savedSettlement, task);

        return toResponse(savedSettlement, updatedVoucher, task);
    }

    @Override
    @Transactional(readOnly = true)
    public SettlementResponse getSettlementById(String settlementVoucherId) {
        String clanId = TenantContext.getClanId();
        ExpenseSettlementVoucher settlement = expenseSettlementVoucherRepository.findById(settlementVoucherId)
                .orElseThrow(() -> new ResourceNotFoundException("Phiếu quyết toán", "settlementVoucherId", settlementVoucherId));

        if (clanId == null || clanId.isBlank() || !clanId.equals(settlement.getClanId())) {
            throw new ResourceNotFoundException("Phiếu quyết toán", "settlementVoucherId", settlementVoucherId);
        }

        AdvanceVoucher voucher = advanceVoucherRepository.findById(settlement.getAdvanceVoucherId())
                .orElse(null);
        EventTaskSummaryDto task = voucher != null ? eventQueryService.findTaskSummary(voucher.getTaskId()).orElse(null) : null;

        validateReadAuthorization(voucher, task);
        return toResponse(settlement, voucher, task);
    }

    @Override
    @Transactional(readOnly = true)
    public ReceiptDownload downloadReceipt(String settlementVoucherId, String fileName) {
        if (!fileName.matches("[0-9a-fA-F-]{36}\\.(jpg|png|pdf)")) {
            throw MediaException.missing();
        }
        ExpenseSettlementVoucher settlement = expenseSettlementVoucherRepository
                .findBySettlementVoucherIdAndClanId(settlementVoucherId, TenantContext.getClanId())
                .orElseThrow(MediaException::missing);
        AdvanceVoucher voucher = advanceVoucherRepository.findById(settlement.getAdvanceVoucherId()).orElse(null);
        EventTaskSummaryDto task = voucher != null ? eventQueryService.findTaskSummary(voucher.getTaskId()).orElse(null) : null;
        validateReadAuthorization(voucher, task);
        String objectKey = receiptDirectory(settlement.getClanId(), settlement.getAdvanceVoucherId()) + "/" + fileName;
        String reference = RECEIPT_BUCKET + "/" + objectKey;
        if (!receiptReferences(settlement.getInvoiceAttachmentUrl()).contains(reference)) {
            throw MediaException.missing();
        }
        if (!storageRegistry.isConfigured()) {
            throw MediaException.unavailable();
        }
        return new ReceiptDownload(storageRegistry.current().open(RECEIPT_BUCKET, objectKey),
                resolveMimeType(fileName.substring(fileName.lastIndexOf('.') + 1)));
    }

    @Override
    @Transactional(readOnly = true)
    public SettlementResponse getSettlementByAdvanceVoucherId(String advanceVoucherId) {
        String clanId = TenantContext.getClanId();
        ExpenseSettlementVoucher settlement = expenseSettlementVoucherRepository.findByAdvanceVoucherId(advanceVoucherId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy phiếu quyết toán của khoản tạm ứng", "SETTLEMENT_NOT_FOUND"));

        if (clanId == null || clanId.isBlank() || !clanId.equals(settlement.getClanId())) {
            throw new ResourceNotFoundException("Không tìm thấy phiếu quyết toán của khoản tạm ứng", "SETTLEMENT_NOT_FOUND");
        }

        AdvanceVoucher voucher = advanceVoucherRepository.findById(advanceVoucherId).orElse(null);
        EventTaskSummaryDto task = voucher != null ? eventQueryService.findTaskSummary(voucher.getTaskId()).orElse(null) : null;

        validateReadAuthorization(voucher, task);
        return toResponse(settlement, voucher, task);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SettlementResponse reconcileSettlement(ReconcileSettlementRequest request) {
        String clanId = TenantContext.getClanId();
        String voucherId = request.advanceVoucherId() != null ? request.advanceVoucherId().trim() : "";

        // 1. Tìm phiếu tạm ứng theo advanceVoucherId hoặc thông qua settlementVoucherId
        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(voucherId)
                .orElseGet(() -> expenseSettlementVoucherRepository.findAdvanceVoucherIdBySettlementId(voucherId)
                        .flatMap(advanceVoucherRepository::findForSettlementUpdate)
                        .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucherId)));

        if (clanId != null && !clanId.isBlank() && voucher.getClanId() != null && !clanId.equals(voucher.getClanId())) {
            throw new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucher.getAdvanceVoucherId());
        }
        String effectiveClanId = voucher.getClanId() != null ? voucher.getClanId() : clanId;

        // 2. Kiểm tra thông tin hạng mục công việc và trạng thái sự kiện
        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId())
                .orElseThrow(() -> new ResourceNotFoundException("Hạng mục công việc", "taskId", voucher.getTaskId()));

        if (eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Không thể đối soát quyết toán cho sự kiện đã đóng (Closed)");
        }

        // 3. Phân quyền: Chỉ Thủ quỹ sự kiện (EventTreasurer) hoặc Trưởng tộc / Admin
        validateTreasurerAuthorization(task.eventId());

        if (currentUserProvider.currentMemberId().filter(id -> id.equals(voucher.getRecipientMemberId())).isPresent()) {
            throw new AccessDeniedException("Không thể tự duyệt quyết toán khoản tạm ứng của mình");
        }

        // 4. Kiểm tra trạng thái phiếu tạm ứng
        if (voucher.getStatus() == AdvanceVoucherStatus.ChoGiaoTien) {
            throw new BusinessRuleException("Phiếu tạm ứng chưa được giao tiền (ChoGiaoTien), không thể đối soát quyết toán");
        }
        if (voucher.getStatus() == AdvanceVoucherStatus.DaHuy) {
            throw new BusinessRuleException("Phiếu tạm ứng này đã bị hủy (DaHuy), không thể đối soát");
        }

        // 5. Xác định số tiền thực chi (actualExpenseAmount)
        Optional<ExpenseSettlementVoucher> existingSettlementOpt =
                expenseSettlementVoucherRepository.findByAdvanceVoucherId(voucher.getAdvanceVoucherId());
        if (existingSettlementOpt.isPresent()) {
            ExpenseSettlementVoucher existing = existingSettlementOpt.get();
            if (existing.getStatus() == ExpenseSettlementStatus.NeedsExplanation) {
                throw new BusinessRuleException("Cần gửi lại chứng từ trước khi duyệt quyết toán");
            }
            if (existing.getStatus() == ExpenseSettlementStatus.Valid
                    || existing.getStatus() == ExpenseSettlementStatus.Settled) {
                return toResponse(existing, voucher, task);
            }
        }

        BigDecimal actualExpenseAmount;
        if (request.actualExpenseAmount() != null) {
            actualExpenseAmount = request.actualExpenseAmount();
        } else if (existingSettlementOpt.isPresent() && existingSettlementOpt.get().getActualExpenseAmount() != null) {
            actualExpenseAmount = existingSettlementOpt.get().getActualExpenseAmount();
        } else {
            actualExpenseAmount = voucher.getAdvanceAmount();
        }

        if (actualExpenseAmount.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessRuleException("Số tiền thực chi không thể âm");
        }

        // External URLs are supplementary notes only. Never dereference user-supplied URLs.
        String prefix = RECEIPT_BUCKET + "/" + receiptDirectory(effectiveClanId, voucher.getAdvanceVoucherId()) + "/";
        var receipt = existingSettlementOpt.map(ExpenseSettlementVoucher::getInvoiceAttachmentUrl)
                .stream().flatMap(value -> receiptReferences(value).stream())
                .filter(reference -> reference.startsWith(prefix)
                        && reference.substring(prefix.length()).matches("[a-zA-Z0-9_-]+[.](jpg|jpeg|png|pdf)"))
                .findFirst();
        boolean fullRefund = actualExpenseAmount.signum() == 0
                && ((request.expenseNotes() != null && !request.expenseNotes().isBlank())
                || existingSettlementOpt.map(ExpenseSettlementVoucher::getExpenseNotes).filter(notes -> !notes.isBlank()).isPresent());
        if (!fullRefund) {
            String reference = receipt.orElseThrow(() -> new BusinessRuleException(
                    "Cần chứng từ hợp lệ hoặc lý do hoàn ứng toàn bộ trước khi duyệt. Vui lòng tải tệp lên, liên kết chỉ để tham khảo."));
            if (!storageRegistry.isConfigured()) throw MediaException.unavailable();
            try (var stream = storageRegistry.current().open(RECEIPT_BUCKET, reference.substring(RECEIPT_BUCKET.length() + 1))) {
                if (stream == null || stream.read() < 0) throw MediaException.missing();
            } catch (java.io.IOException ex) {
                throw MediaException.unavailable();
            }
        }

        // 6. Tính số tiền chênh lệch (thực chi - tạm ứng)
        BigDecimal differenceAmount = actualExpenseAmount.subtract(voucher.getAdvanceAmount());
        boolean exactMatch = differenceAmount.signum() == 0;
        ExpenseSettlementStatus approvedStatus =
                exactMatch ? ExpenseSettlementStatus.Settled : ExpenseSettlementStatus.Valid;
        Instant settledAt = exactMatch ? Instant.now() : null;

        // 7. Giữ phiếu đã duyệt ở trạng thái Valid trong khi chờ hoàn ứng hoặc chi bù.
        String currentAccountId = currentUserProvider.currentAccountId().orElse("SYSTEM");
        ExpenseSettlementVoucher settlement = existingSettlementOpt
                .map(existing -> {
                    existing.setActualExpenseAmount(actualExpenseAmount);
                    existing.setDifferenceAmount(differenceAmount);
                    if (request.expenseNotes() != null && !request.expenseNotes().isBlank()) {
                        existing.setExpenseNotes(request.expenseNotes().trim());
                    }
                    existing.setTreasurerAccountId(currentAccountId);
                    existing.setStatus(approvedStatus);
                    existing.setSettledAt(settledAt);
                    existing.setUpdatedAt(Instant.now());
                    return existing;
                })
                .orElseGet(() -> ExpenseSettlementVoucher.builder()
                        .settlementVoucherId(generateUniqueSettlementVoucherId())
                        .advanceVoucherId(voucher.getAdvanceVoucherId())
                        .clanId(effectiveClanId)
                        .actualExpenseAmount(actualExpenseAmount)
                        .differenceAmount(differenceAmount)
                        .expenseNotes(request.expenseNotes() != null ? request.expenseNotes().trim() : null)
                        .submittedByAccountId(voucher.getCreatedByAccountId())
                        .treasurerAccountId(currentAccountId)
                        .status(approvedStatus)
                        .settledAt(settledAt)
                        .build());

        ExpenseSettlementVoucher savedSettlement = expenseSettlementVoucherRepository.save(settlement);

        // 8. Tất toán ngay khi thực chi khớp số tiền tạm ứng.
        voucher.setStatus(exactMatch ? AdvanceVoucherStatus.DaTatToan : AdvanceVoucherStatus.ChoDoiSoat);
        voucher.setTreasurerAccountId(currentAccountId);
        voucher.setUpdatedAt(Instant.now());
        AdvanceVoucher updatedVoucher = advanceVoucherRepository.save(voucher);

        log.info("US-12: Thủ quỹ {} đã duyệt quyết toán {} cho phiếu tạm ứng {} (thực chi: {}, chênh lệch: {}), trạng thái: {}",
                currentAccountId, savedSettlement.getSettlementVoucherId(), updatedVoucher.getAdvanceVoucherId(),
                actualExpenseAmount, differenceAmount, approvedStatus);

        // 9. Gửi thông báo tới người nhận tạm ứng về việc quyết toán đã được duyệt
        notifyRecipientOnSettlementApproved(updatedVoucher, savedSettlement, task);

        return toResponse(savedSettlement, updatedVoucher, task);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SettlementResponse rejectSettlement(RejectSettlementRequest request) {
        String clanId = TenantContext.getClanId();
        String voucherId = request.advanceVoucherId() != null ? request.advanceVoucherId().trim() : "";

        // 1. Tìm phiếu tạm ứng theo advanceVoucherId hoặc thông qua settlementVoucherId
        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(voucherId)
                .orElseGet(() -> expenseSettlementVoucherRepository.findAdvanceVoucherIdBySettlementId(voucherId)
                        .flatMap(advanceVoucherRepository::findForSettlementUpdate)
                        .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucherId)));

        if (clanId != null && !clanId.isBlank() && voucher.getClanId() != null && !clanId.equals(voucher.getClanId())) {
            throw new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucher.getAdvanceVoucherId());
        }
        String effectiveClanId = voucher.getClanId() != null ? voucher.getClanId() : clanId;

        // 2. Kiểm tra thông tin hạng mục công việc và trạng thái sự kiện
        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId())
                .orElseThrow(() -> new ResourceNotFoundException("Hạng mục công việc", "taskId", voucher.getTaskId()));

        if (eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Không thể từ chối chứng từ cho sự kiện đã đóng (Closed)");
        }

        // 3. Phân quyền: Chỉ Thủ quỹ sự kiện (EventTreasurer) hoặc Trưởng tộc / Admin
        validateTreasurerAuthorization(task.eventId());

        if (currentUserProvider.currentMemberId().filter(id -> id.equals(voucher.getRecipientMemberId())).isPresent()) {
            throw new AccessDeniedException("Không thể tự duyệt quyết toán khoản tạm ứng của mình");
        }

        // 4. Kiểm tra trạng thái phiếu tạm ứng
        if (voucher.getStatus() == AdvanceVoucherStatus.ChoGiaoTien) {
            throw new BusinessRuleException("Phiếu tạm ứng chưa được giao tiền (ChoGiaoTien), không thể từ chối quyết toán");
        }
        if (voucher.getStatus() == AdvanceVoucherStatus.DaHuy) {
            throw new BusinessRuleException("Phiếu tạm ứng này đã bị hủy (DaHuy)");
        }

        String currentAccountId = currentUserProvider.currentAccountId().orElse("SYSTEM");
        String rejectionReason = request.rejectionReason().trim();

        // 5. Cập nhật EXPENSE_SETTLEMENT_VOUCHER với status = 'NeedsExplanation'
        // Yêu cầu phải đã có hồ sơ quyết toán được nộp trước đó; bật cờ chặn khóa sổ sự kiện
        Optional<ExpenseSettlementVoucher> existingSettlementOpt =
                expenseSettlementVoucherRepository.findByAdvanceVoucherId(voucher.getAdvanceVoucherId());

        ExpenseSettlementVoucher existing = existingSettlementOpt.orElseThrow(() ->
                new BusinessRuleException("Chưa có chứng từ quyết toán nào được nộp cho phiếu tạm ứng "
                        + voucher.getAdvanceVoucherId() + ", không thể từ chối"));

        if (existing.getStatus() == ExpenseSettlementStatus.Valid
                || existing.getStatus() == ExpenseSettlementStatus.Settled) {
            throw new BusinessRuleException("Phiếu quyết toán đã được duyệt, không thể từ chối chứng từ");
        }
        existing.setStatus(ExpenseSettlementStatus.NeedsExplanation);
        existing.setRejectionReason(rejectionReason);
        existing.setTreasurerAccountId(currentAccountId);
        existing.setUpdatedAt(Instant.now());

        ExpenseSettlementVoucher savedSettlement = expenseSettlementVoucherRepository.save(existing);

        log.info("US-55: Thủ quỹ {} đã từ chối chứng từ chi cho phiếu tạm ứng {} (phiếu quyết toán: {}), lý do: '{}', trạng thái: NeedsExplanation (đã kích hoạt cờ chặn khóa sổ)",
                currentAccountId, voucher.getAdvanceVoucherId(), savedSettlement.getSettlementVoucherId(), rejectionReason);

        // 6. Gửi thông báo tới người nhận tạm ứng yêu cầu giải trình, nộp lại minh chứng hoặc hoàn ứng
        notifyRecipientOnSettlementRejected(voucher, savedSettlement, task, rejectionReason);

        return toResponse(savedSettlement, voucher, task);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SettlementResponse confirmSettlementBalance(ConfirmSettlementBalanceRequest request) {
        String clanId = TenantContext.getClanId();
        String voucherId = request.advanceVoucherId() != null ? request.advanceVoucherId().trim() : "";

        // 1. Tìm phiếu tạm ứng theo advanceVoucherId hoặc thông qua settlementVoucherId
        AdvanceVoucher voucher = advanceVoucherRepository.findForSettlementUpdate(voucherId)
                .orElseGet(() -> expenseSettlementVoucherRepository.findAdvanceVoucherIdBySettlementId(voucherId)
                        .flatMap(advanceVoucherRepository::findForSettlementUpdate)
                        .orElseThrow(() -> new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucherId)));

        if (clanId != null && !clanId.isBlank() && voucher.getClanId() != null && !clanId.equals(voucher.getClanId())) {
            throw new ResourceNotFoundException("Phiếu tạm ứng", "advanceVoucherId", voucher.getAdvanceVoucherId());
        }

        // 2. Kiểm tra thông tin hạng mục công việc và trạng thái sự kiện
        EventTaskSummaryDto task = eventQueryService.findTaskSummary(voucher.getTaskId())
                .orElseThrow(() -> new ResourceNotFoundException("Hạng mục công việc", "taskId", voucher.getTaskId()));

        if (eventQueryService.isEventClosed(task.eventId())) {
            throw new BusinessRuleException("Không thể xác nhận chênh lệch tất toán cho sự kiện đã đóng (Closed)");
        }

        // 3. Phân quyền: Chỉ Thủ quỹ sự kiện (EventTreasurer) hoặc Trưởng tộc / Admin
        validateTreasurerAuthorization(task.eventId());

        if (currentUserProvider.currentMemberId().filter(id -> id.equals(voucher.getRecipientMemberId())).isPresent()) {
            throw new AccessDeniedException("Không thể tự xác nhận hoàn ứng/chi bù cho khoản tạm ứng của mình");
        }

        // 4. Lấy phiếu quyết toán
        ExpenseSettlementVoucher settlement = expenseSettlementVoucherRepository.findByAdvanceVoucherId(voucher.getAdvanceVoucherId())
                .orElseThrow(() -> new BusinessRuleException(
                        "Chưa có phiếu quyết toán nào cho phiếu tạm ứng " + voucher.getAdvanceVoucherId() + ". Cần nộp chứng từ và đối soát trước."));

        if (settlement.getStatus() == ExpenseSettlementStatus.Settled) {
            return toResponse(settlement, voucher, task);
        }
        if (settlement.getStatus() != ExpenseSettlementStatus.Valid) {
            throw new BusinessRuleException("Cần duyệt quyết toán trước khi xác nhận hoàn ứng hoặc chi bù");
        }

        String currentAccountId = currentUserProvider.currentAccountId().orElse("SYSTEM");
        BigDecimal diff = settlement.getDifferenceAmount();
        BigDecimal expectedAmount = diff != null ? diff.abs() : BigDecimal.ZERO;
        BigDecimal confirmAmount = request.amount() != null ? request.amount() : expectedAmount;
        if (confirmAmount.compareTo(expectedAmount) != 0) {
            throw new BusinessRuleException("Số tiền xác nhận phải bằng khoản chênh lệch");
        }

        // 5. Cập nhật ghi chú nếu có
        StringBuilder notesBuilder = new StringBuilder();
        if (settlement.getExpenseNotes() != null && !settlement.getExpenseNotes().isBlank()) {
            notesBuilder.append(settlement.getExpenseNotes()).append(" | ");
        }
        if (diff != null && diff.compareTo(BigDecimal.ZERO) < 0) {
            notesBuilder.append(String.format("Đã hoàn ứng tiền thừa: %s đ", formatCurrency(confirmAmount)));
        } else if (diff != null && diff.compareTo(BigDecimal.ZERO) > 0) {
            notesBuilder.append(String.format("Đã chi bù tiền thiếu: %s đ", formatCurrency(confirmAmount)));
        } else {
            notesBuilder.append("Khớp đúng 0 đ (không cần bù/hoàn)");
        }
        if (request.paymentMethod() != null && !request.paymentMethod().isBlank()) {
            notesBuilder.append(" [Hình thức: ").append(request.paymentMethod().trim()).append("]");
        }
        if (request.notes() != null && !request.notes().isBlank()) {
            notesBuilder.append(" (").append(request.notes().trim()).append(")");
        }

        // 6. Đóng trạng thái quyết toán sang 'Settled'
        settlement.setStatus(ExpenseSettlementStatus.Settled);
        settlement.setSettledAt(Instant.now());
        settlement.setTreasurerAccountId(currentAccountId);
        settlement.setExpenseNotes(notesBuilder.toString());
        settlement.setUpdatedAt(Instant.now());
        ExpenseSettlementVoucher savedSettlement = expenseSettlementVoucherRepository.save(settlement);

        // 7. Đóng trạng thái phiếu tạm ứng sang 'DaTatToan'
        voucher.setStatus(AdvanceVoucherStatus.DaTatToan);
        voucher.setTreasurerAccountId(currentAccountId);
        voucher.setUpdatedAt(Instant.now());
        AdvanceVoucher updatedVoucher = advanceVoucherRepository.save(voucher);

        log.info("US-56: Thủ quỹ {} đã xác nhận chênh lệch và đóng tất toán Settled cho phiếu tạm ứng {} (quyết toán: {}), số tiền: {}",
                currentAccountId, voucher.getAdvanceVoucherId(), savedSettlement.getSettlementVoucherId(), confirmAmount);

        // 8. Gửi thông báo cho người nhận tạm ứng
        notifyRecipientOnSettledFinalized(updatedVoucher, savedSettlement, task, confirmAmount, diff != null ? diff : BigDecimal.ZERO);

        return toResponse(savedSettlement, updatedVoucher, task);
    }

    // ------------------------------------------------------------------------- Helpers

    private void validateReadAuthorization(AdvanceVoucher voucher, EventTaskSummaryDto task) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN) || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return;
        }
        String memberId = currentUserProvider.currentMemberId().orElse(null);
        if (memberId != null && voucher != null) {
            if (memberId.equals(voucher.getRecipientMemberId())) {
                return;
            }
            if (task != null && task.eventId() != null) {
                Set<EventRole> roles = eventQueryService.getMemberRolesInEventForRead(task.eventId(), memberId);
                if (roles.contains(EventRole.HeadOfOrganizer)
                        || roles.contains(EventRole.OrganizerMember)
                        || roles.contains(EventRole.EventTreasurer)) {
                    return;
                }
            }
        }
        throw new AccessDeniedException("Bạn không có quyền truy cập phiếu quyết toán này");
    }

    private void validateSubmitAuthorization(AdvanceVoucher voucher, String eventId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)
                || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return;
        }

        Optional<String> currentMemberId = currentUserProvider.currentMemberId();
        if (currentMemberId.isPresent()) {
            // Người nhận tiền tạm ứng có quyền nộp chứng từ quyết toán
            if (currentMemberId.get().equals(voucher.getRecipientMemberId())) {
                return;
            }

            // Hoặc nhân sự Ban tổ chức sự kiện
            Set<EventRole> roles = eventQueryService.getActiveWriteRolesInEvent(eventId, currentMemberId.get());
            if (roles.contains(EventRole.HeadOfOrganizer)
                    || roles.contains(EventRole.OrganizerMember)
                    || roles.contains(EventRole.EventTreasurer)) {
                return;
            }
        }

        throw new AccessDeniedException("Chỉ người nhận tiền tạm ứng hoặc Ban tổ chức sự kiện mới có quyền nộp chứng từ quyết toán");
    }

    private void validateTreasurerAuthorization(String eventId) {
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN)
                || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) {
            return;
        }

        Optional<String> currentMemberId = currentUserProvider.currentMemberId();
        if (currentMemberId.isPresent()) {
            Set<EventRole> roles = eventQueryService.getActiveWriteRolesInEvent(eventId, currentMemberId.get());
            if (roles.contains(EventRole.EventTreasurer)) {
                return;
            }
        }

        throw new AccessDeniedException("Chỉ Thủ quỹ sự kiện hoặc Trưởng tộc mới có quyền đối soát và duyệt quyết toán");
    }

    private void validateAdvanceVoucherStatusForSubmission(AdvanceVoucher voucher) {
        if (voucher.getStatus() == AdvanceVoucherStatus.ChoGiaoTien) {
            throw new BusinessRuleException("Phiếu tạm ứng chưa được giao tiền (ChoGiaoTien), không thể nộp chứng từ quyết toán");
        }
        if (voucher.getStatus() == AdvanceVoucherStatus.DaTatToan) {
            throw new BusinessRuleException("Phiếu tạm ứng này đã được tất toán (DaTatToan)");
        }
        if (voucher.getStatus() == AdvanceVoucherStatus.DaHuy) {
            throw new BusinessRuleException("Phiếu tạm ứng này đã bị hủy (DaHuy)");
        }
    }

    private List<String> receiptReferences(String references) {
        return references == null ? List.of() : Arrays.stream(references.split("[,;\\n]"))
                .map(String::trim)
                .filter(reference -> !reference.isEmpty())
                .toList();
    }

    private boolean isWebReceiptLink(String reference) {
        try {
            URI uri = URI.create(reference);
            return uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String processReceiptUploads(List<MultipartFile> files, String attachmentLinks, String clanId, String advanceVoucherId) {
        List<String> uploadedUrls = new ArrayList<>();

        List<String> links = receiptReferences(attachmentLinks);
        if (links.stream().anyMatch(link -> !isWebReceiptLink(link))) {
            throw new BusinessRuleException("Đường dẫn chứng từ phải dùng HTTP hoặc HTTPS");
        }
        if (files != null && files.stream().anyMatch(file -> file != null && !file.isEmpty())) {
            if (!storageRegistry.isConfigured()) {
                throw MediaException.unavailable();
            }
            var validatedFiles = files.stream().filter(file -> file != null && !file.isEmpty())
                    .map(file -> mediaFileValidator.validate(file, false)).toList();
            for (var file : validatedFiles) {
                uploadedUrls.add(uploadSingleReceipt(file, clanId, advanceVoucherId));
            }
        }
        uploadedUrls.addAll(links);

        if (uploadedUrls.isEmpty()) {
            return null;
        }

        return String.join(", ", uploadedUrls);
    }

    private String uploadSingleReceipt(MediaFileValidator.Validated file, String clanId, String advanceVoucherId) {
        String fileSegment = UUID.randomUUID() + "." + file.extension();
        String objectKey = receiptDirectory(clanId, advanceVoucherId) + "/" + fileSegment;

        storageRegistry.current().put(RECEIPT_BUCKET, objectKey, file.bytes(), file.mimeType());

        return RECEIPT_BUCKET + "/" + objectKey;
    }

    private String receiptDirectory(String clanId, String advanceVoucherId) {
        return sanitizeSegment(clanId != null ? clanId : "CLAN") + "/" + sanitizeSegment(advanceVoucherId);
    }

    private String resolveMimeType(String extension) {
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "pdf" -> "application/pdf";
            default -> "image/jpeg";
        };
    }

    private String sanitizeSegment(String input) {
        if (input == null || input.isBlank()) {
            return "DEFAULT";
        }
        String sanitized = input.replaceAll("[^a-zA-Z0-9_-]", "_");
        return sanitized.length() <= 20 ? sanitized : sanitized.substring(0, 20);
    }

    private void notifyTreasurerOnReceiptsSubmitted(AdvanceVoucher voucher, ExpenseSettlementVoucher settlement, EventTaskSummaryDto task) {
        try {
            Set<String> recipientAccountIds = new LinkedHashSet<>();

            // 1. Nếu phiếu tạm ứng đã có Thủ quỹ giao tiền trước đó
            if (voucher.getTreasurerAccountId() != null && !voucher.getTreasurerAccountId().isBlank()) {
                recipientAccountIds.add(voucher.getTreasurerAccountId().trim());
            }

            // 2. Tìm các nhân sự có vai trò Thủ quỹ sự kiện (EventTreasurer)
            Set<String> treasurerMemberIds = eventQueryService.findTreasurerMemberIds(task.eventId());
            if (!treasurerMemberIds.isEmpty()) {
                Map<String, AccountSummaryDto> accounts = identityRoleCommandService.findAccountsByMemberIds(treasurerMemberIds);
                accounts.values().stream()
                        .map(AccountSummaryDto::accountId)
                        .filter(Objects::nonNull)
                        .forEach(recipientAccountIds::add);
            }

            // 3. Dự phòng: nếu chưa có tài khoản thủ quỹ nào, thông báo cho người lập phiếu hoặc BTC
            if (recipientAccountIds.isEmpty()) {
                if (voucher.getCreatedByAccountId() != null && !voucher.getCreatedByAccountId().isBlank()) {
                    recipientAccountIds.add(voucher.getCreatedByAccountId().trim());
                }
                Set<String> btcMemberIds = eventQueryService.findOrganizerMemberIds(task.eventId());
                if (!btcMemberIds.isEmpty()) {
                    Map<String, AccountSummaryDto> btcAccounts = identityRoleCommandService.findAccountsByMemberIds(btcMemberIds);
                    btcAccounts.values().stream()
                            .map(AccountSummaryDto::accountId)
                            .filter(Objects::nonNull)
                            .forEach(recipientAccountIds::add);
                }
            }

            String recipientName = genealogyQueryService.findMemberSummary(voucher.getRecipientMemberId())
                    .map(MemberSummaryDto::fullName)
                    .orElse(voucher.getRecipientMemberId());

            String formattedActual = formatCurrency(settlement.getActualExpenseAmount());
            String formattedDiff = formatCurrency(settlement.getDifferenceAmount().abs());
            String diffDescription = settlement.getDifferenceAmount().compareTo(BigDecimal.ZERO) > 0
                    ? "Chi thêm " + formattedDiff + " đ"
                    : (settlement.getDifferenceAmount().compareTo(BigDecimal.ZERO) < 0
                    ? "Hoàn trả " + formattedDiff + " đ"
                    : "Khớp đúng 0 đ");

            String title = "Chứng từ quyết toán mới đã nộp - Phiếu " + voucher.getAdvanceVoucherId();
            String content = String.format(
                    "Thành viên %s đã nộp hóa đơn/chứng từ quyết toán cho phiếu %s (công việc '%s'). Thực chi: %s đ (%s). Trạng thái chuyển sang 'Chờ đối soát'.",
                    recipientName, voucher.getAdvanceVoucherId(), task.taskName(), formattedActual, diffDescription);

            for (String accountId : recipientAccountIds) {
                notificationService.notify(NotificationCommand.builder()
                        .clanId(voucher.getClanId())
                        .recipientAccountId(accountId)
                        .category(NotificationCategory.Finance)
                        .title(title)
                        .content(content)
                        .referenceType("SETTLEMENT_VOUCHER")
                        .referenceId(settlement.getSettlementVoucherId())
                        .build());
            }
        } catch (Exception ex) {
            log.warn("US-54: Không thể gửi thông báo nộp chứng từ cho Thủ quỹ: {}", ex.getMessage());
        }
    }

    private void notifyRecipientOnSettlementApproved(AdvanceVoucher voucher, ExpenseSettlementVoucher settlement, EventTaskSummaryDto task) {
        try {
            Optional<AccountSummaryDto> accountOpt = identityRoleCommandService.findAccountByMemberId(voucher.getRecipientMemberId());
            if (accountOpt.isEmpty()) {
                return;
            }
            String accountId = accountOpt.get().accountId();
            String formattedActual = formatCurrency(settlement.getActualExpenseAmount());
            String formattedDiff = formatCurrency(settlement.getDifferenceAmount().abs());
            String diffDescription = settlement.getDifferenceAmount().compareTo(BigDecimal.ZERO) > 0
                    ? "Chi thêm " + formattedDiff + " đ"
                    : (settlement.getDifferenceAmount().compareTo(BigDecimal.ZERO) < 0
                    ? "Hoàn trả quỹ " + formattedDiff + " đ"
                    : "Khớp đúng 0 đ");

            String title = "Phiếu quyết toán đã được duyệt - Phiếu " + voucher.getAdvanceVoucherId();
            String content = String.format(
                    "Thủ quỹ đã duyệt quyết toán cho phiếu %s (công việc '%s'). Thực chi duyệt: %s đ (%s). %s",
                    voucher.getAdvanceVoucherId(), task.taskName(), formattedActual, diffDescription,
                    settlement.getStatus() == ExpenseSettlementStatus.Settled
                            ? "Phiếu đã tất toán."
                            : "Phiếu đang chờ xác nhận hoàn ứng hoặc chi bù.");

            notificationService.notify(NotificationCommand.builder()
                    .clanId(voucher.getClanId())
                    .recipientAccountId(accountId)
                    .category(NotificationCategory.Finance)
                    .title(title)
                    .content(content)
                    .referenceType("SETTLEMENT_VOUCHER")
                    .referenceId(settlement.getSettlementVoucherId())
                    .build());
        } catch (Exception ex) {
            log.warn("US-12: Không thể gửi thông báo duyệt quyết toán cho người nhận tạm ứng: {}", ex.getMessage());
        }
    }

    private void notifyRecipientOnSettlementRejected(AdvanceVoucher voucher, ExpenseSettlementVoucher settlement, EventTaskSummaryDto task, String reason) {
        try {
            Optional<AccountSummaryDto> accountOpt = identityRoleCommandService.findAccountByMemberId(voucher.getRecipientMemberId());
            if (accountOpt.isEmpty()) {
                return;
            }
            String accountId = accountOpt.get().accountId();
            String title = "Chứng từ quyết toán bị từ chối - Yêu cầu giải trình: " + voucher.getAdvanceVoucherId();
            String content = String.format(
                    "Thủ quỹ đã từ chối chứng từ quyết toán của phiếu %s (công việc '%s') với lý do: \"%s\". Vui lòng nộp lại minh chứng hợp lệ hoặc hoàn trả tạm ứng cho ban tổ chức.",
                    voucher.getAdvanceVoucherId(), task.taskName(), reason);

            notificationService.notify(NotificationCommand.builder()
                    .clanId(voucher.getClanId())
                    .recipientAccountId(accountId)
                    .category(NotificationCategory.Finance)
                    .title(title)
                    .content(content)
                    .referenceType("SETTLEMENT_VOUCHER")
                    .referenceId(settlement.getSettlementVoucherId())
                    .build());
        } catch (Exception ex) {
            log.warn("US-55: Không thể gửi thông báo từ chối chứng từ cho người nhận tạm ứng: {}", ex.getMessage());
        }
    }

    private void notifyRecipientOnSettledFinalized(AdvanceVoucher voucher, ExpenseSettlementVoucher settlement,
                                                   EventTaskSummaryDto task, BigDecimal confirmAmount, BigDecimal diff) {
        try {
            Optional<AccountSummaryDto> accountOpt = identityRoleCommandService.findAccountByMemberId(voucher.getRecipientMemberId());
            if (accountOpt.isEmpty()) {
                return;
            }
            String accountId = accountOpt.get().accountId();
            String actionDesc = diff.compareTo(BigDecimal.ZERO) < 0
                    ? "nhận lại tiền thừa (hoàn ứng) " + formatCurrency(confirmAmount) + " đ"
                    : (diff.compareTo(BigDecimal.ZERO) > 0
                    ? "chi bù tiền thiếu " + formatCurrency(confirmAmount) + " đ"
                    : "xác nhận số liệu khớp đúng 0 đ");

            String title = "Đã hoàn tất tất toán quyết toán - Phiếu " + voucher.getAdvanceVoucherId();
            String content = String.format(
                    "Thủ quỹ đã xác nhận %s cho phiếu %s (công việc '%s') và chính thức đóng khoản tạm ứng sang trạng thái 'Đã tất toán' (Settled).",
                    actionDesc, voucher.getAdvanceVoucherId(), task.taskName());

            notificationService.notify(NotificationCommand.builder()
                    .clanId(voucher.getClanId())
                    .recipientAccountId(accountId)
                    .category(NotificationCategory.Finance)
                    .title(title)
                    .content(content)
                    .referenceType("SETTLEMENT_VOUCHER")
                    .referenceId(settlement.getSettlementVoucherId())
                    .build());
        } catch (Exception ex) {
            log.warn("US-56: Không thể gửi thông báo đóng tất toán cho người nhận tạm ứng: {}", ex.getMessage());
        }
    }

    private SettlementResponse toResponse(ExpenseSettlementVoucher s, AdvanceVoucher v, EventTaskSummaryDto task) {
        String taskId = task != null ? task.taskId() : (v != null ? v.getTaskId() : null);
        String taskName = task != null ? task.taskName() : null;
        String eventId = task != null ? task.eventId() : null;
        String eventName = null;
        if (eventId != null) {
            eventName = eventQueryService.findEventSummary(eventId)
                    .map(EventSummaryDto::eventName)
                    .orElse(null);
        }

        String recipientMemberId = v != null ? v.getRecipientMemberId() : null;
        String recipientName = recipientMemberId != null
                ? genealogyQueryService.findMemberSummary(recipientMemberId).map(MemberSummaryDto::fullName).orElse(recipientMemberId)
                : null;

        BigDecimal advanceAmount = v != null ? v.getAdvanceAmount() : BigDecimal.ZERO;
        AdvanceVoucherStatus advanceStatus = v != null ? v.getStatus() : null;

        String treasurerName = s.getTreasurerAccountId();

        return new SettlementResponse(
                s.getSettlementVoucherId(),
                s.getAdvanceVoucherId(),
                taskId,
                taskName,
                eventId,
                eventName,
                s.getClanId(),
                recipientMemberId,
                recipientName,
                advanceAmount,
                s.getActualExpenseAmount(),
                s.getDifferenceAmount(),
                s.getInvoiceAttachmentUrl(),
                s.getExpenseNotes(),
                advanceStatus,
                s.getStatus(),
                s.getSubmittedByAccountId(),
                s.getTreasurerAccountId(),
                treasurerName,
                s.getRejectionReason(),
                s.getSettledAt(),
                s.getCreatedAt(),
                s.getUpdatedAt()
        );
    }

    private String generateUniqueSettlementVoucherId() {
        for (int i = 0; i < 5; i++) {
            String candidate = settlementVoucherIdGenerator.generate();
            if (!expenseSettlementVoucherRepository.existsById(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Không thể sinh mã phiếu quyết toán duy nhất sau 5 lần thử");
    }

    private String formatCurrency(BigDecimal amount) {
        if (amount == null) return "0";
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.of("vi", "VN"));
        symbols.setGroupingSeparator('.');
        symbols.setDecimalSeparator(',');
        DecimalFormat formatter = new DecimalFormat("#,###", symbols);
        return formatter.format(amount);
    }
}
