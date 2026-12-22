package com.familyfund.contribution.internal.service;

import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.dto.request.*;
import com.familyfund.contribution.internal.dto.response.*;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.storage.MediaFileValidator;
import com.familyfund.core.storage.StorageRegistry;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.utils.BankBinDirectory;
import com.familyfund.contribution.internal.util.MoneyToWordsConverter;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.ClanBankingInfoDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class VietQrServiceImpl implements VietQrService {
    private static final Pattern PAYMENT_REFERENCE = Pattern.compile("(?i)\\b(FFQ[A-F0-9]{24})\\b");

    @Value("${app.vietqr.template:compact2}")
    private String template;

    @Value("${app.storage.bucket:member-media}")
    private String storageBucket = "member-media";

    private final CashContributionService cashContributionService;
    private final CashContributionRepository cashContributionRepository;
    private final EventQueryService eventQueryService;
    private final GenealogyQueryService genealogyQueryService;
    private final CurrentUserProvider currentUserProvider;
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final MediaFileValidator mediaFileValidator;
    private final StorageRegistry storageRegistry;

    @Override
    @Transactional
    public VietQrResponse generateVietQr(GenerateVietQrRequest request) {
        String owner = requireAccount();
        EventSummaryDto event = requireOpenEvent(request.eventId(), TenantContext.getClanId());
        String callerMember = currentUserProvider.currentMemberId()
                .orElseThrow(() -> new AccessDeniedException("Tài khoản chưa liên kết hồ sơ thành viên"));
        MemberSummaryDto member = requireMember(callerMember, event.clanId());
        if (request.memberId() != null && !request.memberId().isBlank()
                && !member.memberId().equals(request.memberId())) {
            throw new AccessDeniedException("Chỉ có thể tạo VietQR bằng hồ sơ của bạn");
        }
        if (request.amount().stripTrailingZeros().scale() > 0 || request.amount().precision() - request.amount().scale() > 16) {
            throw new BusinessRuleException("Số tiền đóng góp phải là số nguyên VND hợp lệ");
        }
        List<MemberAllocationRequest> allocations = request.allocations() == null ? List.of() : request.allocations();
        verifyAllocations(allocations, request.amount(), event.clanId());
        ClanBankingInfoDto banking = genealogyQueryService.getClanBankingInfo(event.clanId())
                .filter(info -> info.bankBin() != null && info.bankBin().matches("[0-9]{6}")
                        && info.bankAccountNumber() != null && !info.bankAccountNumber().isBlank()
                        && info.bankAccountName() != null && !info.bankAccountName().isBlank())
                .orElseThrow(() -> new BusinessRuleException("Dòng họ chưa cấu hình tài khoản nhận VietQR"));
        String accountNumber = banking.bankAccountNumber().trim();
        String accountName = banking.bankAccountName().trim();
        String qrTemplate = banking.qrTemplate() == null || banking.qrTemplate().isBlank() ? template : banking.qrTemplate();
        String paymentId = "FFQ" + UUID.randomUUID().toString().replace("-", "").substring(0, 24).toUpperCase(Locale.ROOT);
        // VietinBank's SePay integration only reports incoming transfers whose memo starts with SEVQR.
        // Keep the unique FFQ reference after the prefix so webhook reconciliation can still match the payment.
        String transferContent = "SEVQR " + paymentId;
        jdbc.sql("""
                INSERT INTO vietqr_contribution_payments
                    (payment_id, clan_id, event_id, payer_member_id, requested_by, amount, bank_account_number, allocations_json)
                VALUES (:id, :clan, :event, :payer, :owner, :amount, :account, :allocations)
                """)
                .param("id", paymentId).param("clan", event.clanId()).param("event", event.eventId())
                .param("payer", member.memberId()).param("owner", owner).param("amount", request.amount())
                .param("account", accountNumber).param("allocations", objectMapper.writeValueAsString(allocations))
                .update();
        long amount = request.amount().longValueExact();
        String url = String.format("https://img.vietqr.io/image/%s-%s-%s.png?amount=%d&addInfo=%s&accountName=%s",
                banking.bankBin(), accountNumber, qrTemplate, amount,
                URLEncoder.encode(transferContent, StandardCharsets.UTF_8),
                URLEncoder.encode(accountName, StandardCharsets.UTF_8));
        String payload = String.format("vietqr://transfer?bin=%s&acc=%s&amt=%d&desc=%s",
                banking.bankBin(), accountNumber, amount,
                URLEncoder.encode(transferContent, StandardCharsets.UTF_8));
        return new VietQrResponse(url, payload, banking.bankBin(), BankBinDirectory.lookupBankName(banking.bankBin()),
                accountNumber, accountName, request.amount(), transferContent, event.eventId(), event.eventName(),
                member.memberId(), member.fullName(), paymentId);
    }

    @Override
    @Transactional(readOnly = true)
    public ElectronicReceiptResponse getPaymentReceipt(String paymentId) {
        Payment payment = findPayment(paymentId, false);
        if (!payment.clanId().equals(TenantContext.getClanId()) || !payment.owner().equals(requireAccount())) {
            throw missingPayment(paymentId);
        }
        return payment.contributionId() == null ? null : receipt(payment);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UnreconciledContributionResponse> getPendingPayments(String eventId) {
        EventSummaryDto event = requireOpenEvent(eventId, TenantContext.getClanId());
        requireTreasurer(eventId, event.clanId());
        return jdbc.sql("""
                SELECT * FROM vietqr_contribution_payments
                WHERE clan_id = :clan AND event_id = :event AND contribution_id IS NULL
                ORDER BY created_at DESC
                """).param("clan", event.clanId()).param("event", eventId)
                .query((row, index) -> mapPayment(row)).list().stream()
                .map(payment -> new UnreconciledContributionResponse(payment.id(), payment.id(), event.eventId(),
                        event.eventName(), payment.memberId(),
                        requireMember(payment.memberId(), event.clanId()).fullName(),
                        payment.amount(), MoneyToWordsConverter.toVietnameseWords(payment.amount()),
                        payment.createdAt(), null, null, false))
                .toList();
    }

    @Override
    @Transactional
    public ElectronicReceiptResponse confirmPayment(String paymentId, ReconcileContributionRequest request) {
        Payment payment = findPayment(paymentId, true);
        EventSummaryDto event = requireOpenEvent(payment.eventId(), TenantContext.getClanId());
        requireTreasurer(event.eventId(), event.clanId());
        String accountId = requireAccount();
        return complete(payment, request.bankTransactionCode().strip(), request.transferProofUrl(), accountId, accountId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> uploadTransferProof(String paymentId, MultipartFile file) {
        Payment payment = findPayment(paymentId, false);
        EventSummaryDto event = requireOpenEvent(payment.eventId(), TenantContext.getClanId());
        requireTreasurer(event.eventId(), event.clanId());

        MediaFileValidator.Validated validated = mediaFileValidator.validate(file, false);
        String ext = validated.extension() == null || validated.extension().isBlank() ? "jpg" : validated.extension().toLowerCase(Locale.ROOT);
        if ("jpeg".equals(ext)) ext = "jpg";
        String clanSegment = sanitizeStorageSegment(event.clanId());
        String paymentSegment = sanitizeStorageSegment(payment.id());
        String fileSegment = UUID.randomUUID() + "." + ext;
        String objectKey = clanSegment + "/" + paymentSegment + "/" + fileSegment;
        String bucket = (storageBucket == null || storageBucket.isBlank()) ? "member-media" : storageBucket.trim();
        String proofRef = bucket + "/" + objectKey;

        boolean storedRemotely = false;
        if (storageRegistry != null && storageRegistry.isConfigured()) {
            try {
                storageRegistry.current().put(bucket, objectKey, validated.bytes(), validated.mimeType());
                storedRemotely = true;
            } catch (RuntimeException ignored) {
                // Fall back to local proof storage if the remote bucket is unavailable in local dev.
            }
        }
        if (!storedRemotely) {
            try {
                Path dir = Path.of("uploads", "reconciliation-proofs", clanSegment, paymentSegment);
                Files.createDirectories(dir);
                Files.write(dir.resolve(fileSegment), validated.bytes());
            } catch (IOException ex) {
                throw new BusinessRuleException("Không thể lưu ảnh sao kê đối soát: " + ex.getMessage());
            }
        }
        return Map.of(
                "proofUrl", proofRef,
                "fileName", validated.originalFilename() == null ? fileSegment : validated.originalFilename()
        );
    }

    private static String sanitizeStorageSegment(String raw) {
        if (raw == null || raw.isBlank()) return "DEFAULT";
        String cleaned = raw.replaceAll("[^a-zA-Z0-9_-]", "");
        if (cleaned.isEmpty()) return "DEFAULT";
        return cleaned.length() > 20 ? cleaned.substring(0, 20) : cleaned;
    }

    @Override
    @Transactional
    public WebhookPaymentResultResponse processPaymentWebhook(VietQrWebhookPayload payload) {
        String bankCode = payload.referenceCode() == null ? "" : payload.referenceCode().strip();
        var matcher = PAYMENT_REFERENCE.matcher(payload.content() == null ? "" : payload.content());
        if (bankCode.isEmpty() || bankCode.length() > 100 || !"in".equalsIgnoreCase(payload.transferType())
                || !matcher.find()) {
            return rejected(bankCode);
        }
        String paymentId = matcher.group(1).toUpperCase(Locale.ROOT);
        if (matcher.find()) return rejected(bankCode);
        Payment payment = jdbc.sql("SELECT * FROM vietqr_contribution_payments WHERE payment_id = :id FOR UPDATE")
                .param("id", paymentId).query((row, index) -> mapPayment(row)).optional().orElse(null);
        if (payment == null || payload.transferAmount() == null
                || payment.amount().compareTo(payload.transferAmount()) != 0
                || !payment.bankAccount().equals(payload.accountNumber() == null ? "" : payload.accountNumber().strip())) {
            return rejected(bankCode);
        }

        String originalClan = TenantContext.getClanId();
        try {
            TenantContext.setClanId(payment.clanId());
            ElectronicReceiptResponse receipt = complete(payment, bankCode, null, "VietQR-Webhook", null);
            return new WebhookPaymentResultResponse(true, "Đã xác nhận chuyển khoản VietQR", bankCode,
                    receipt.contributionId(), receipt.receiptNumber(), receipt);
        } finally {
            TenantContext.setClanId(originalClan);
        }
    }

    private ElectronicReceiptResponse complete(Payment payment, String bankCode, String proof, String confirmedBy,
                                               String receiver) {
        if (payment.contributionId() != null) {
            if (bankCode.equals(payment.bankCode())) return receipt(payment);
            throw new BusinessRuleException("Lượt VietQR đã được xác nhận bằng giao dịch khác");
        }
        cashContributionRepository.lockBankTransactionCode(bankCode);
        if (cashContributionRepository.findByBankTransactionCode(bankCode).isPresent()) {
            throw new BusinessRuleException("Giao dịch ngân hàng đã được ghi nhận");
        }
        var allocations = objectMapper.readValue(payment.allocations(), MemberAllocationRequest[].class);
        ElectronicReceiptResponse receipt = cashContributionService.recordVerifiedTransfer(
                new RecordCashContributionRequest(payment.eventId(), payment.memberId(), payment.amount(),
                        PaymentMethod.BankTransfer, List.of(allocations)),
                bankCode, proof, confirmedBy, receiver);
        jdbc.sql("""
                UPDATE vietqr_contribution_payments SET contribution_id = :contribution, bank_transaction_code = :code
                WHERE payment_id = :id
                """).param("contribution", receipt.contributionId()).param("code", bankCode).param("id", payment.id()).update();
        return receipt;
    }

    private ElectronicReceiptResponse receipt(Payment payment) {
        var cash = cashContributionRepository.findById(payment.contributionId()).orElseThrow(() -> missingPayment(payment.id()));
        return cashContributionService.getReceiptByReceiptNumber(cash.getReceiptNumber());
    }

    private void verifyAllocations(List<MemberAllocationRequest> allocations, BigDecimal amount, String clanId) {
        if (allocations.isEmpty()) return;
        Set<String> members = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (var allocation : allocations) {
            if (!members.add(allocation.memberId()) || allocation.amount().signum() <= 0
                    || allocation.amount().stripTrailingZeros().scale() > 0) {
                throw new BusinessRuleException("Phân bổ đóng góp phải dùng số nguyên VND và không trùng thành viên");
            }
            requireMember(allocation.memberId(), clanId);
            total = total.add(allocation.amount());
        }
        if (amount.compareTo(total) != 0) {
            throw new BusinessRuleException("Tổng phân bổ phải bằng số tiền chuyển khoản");
        }
    }

    private MemberSummaryDto requireMember(String id, String clanId) {
        return genealogyQueryService.findMemberSummary(id).filter(member -> clanId.equals(member.clanId()))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên trong dòng họ"));
    }

    private EventSummaryDto requireOpenEvent(String id, String clanId) {
        EventSummaryDto event = eventQueryService.findEventSummary(id).filter(item -> clanId.equals(item.clanId()))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện trong dòng họ"));
        if (event.status() == EventStatus.Closed) throw new BusinessRuleException("Sự kiện đã khóa sổ");
        return event;
    }

    private void requireTreasurer(String eventId, String clanId) {
        String memberId = currentUserProvider.currentMemberId()
                .orElseThrow(() -> new AccessDeniedException("Tài khoản chưa liên kết hồ sơ thành viên"));
        requireMember(memberId, clanId);
        if (currentUserProvider.hasAuthority(SystemRoles.ADMIN) || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)) return;
        Set<EventRole> roles = eventQueryService.getActiveWriteRolesInEvent(eventId, memberId);
        if (!roles.contains(EventRole.EventTreasurer) && !roles.contains(EventRole.HeadOfOrganizer)) {
            throw new AccessDeniedException("Bạn không có quyền đối soát sự kiện này");
        }
    }

    private String requireAccount() {
        return currentUserProvider.currentAccountId()
                .orElseThrow(() -> new AccessDeniedException("Vui lòng đăng nhập"));
    }

    private Payment findPayment(String id, boolean lock) {
        String sql = "SELECT * FROM vietqr_contribution_payments WHERE payment_id = :id";
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql).param("id", id)
                .query((row, index) -> mapPayment(row)).optional().orElseThrow(() -> missingPayment(id));
    }

    private Payment mapPayment(ResultSet row) throws SQLException {
        return new Payment(row.getString("payment_id"), row.getString("clan_id"), row.getString("event_id"),
                row.getString("payer_member_id"), row.getString("requested_by"), row.getBigDecimal("amount"),
                row.getString("bank_account_number"), row.getString("allocations_json"), row.getTimestamp("created_at").toInstant(),
                row.getString("contribution_id"), row.getString("bank_transaction_code"));
    }

    private ResourceNotFoundException missingPayment(String id) {
        return new ResourceNotFoundException("Lượt VietQR", "paymentId", id);
    }

    private WebhookPaymentResultResponse rejected(String bankCode) {
        return new WebhookPaymentResultResponse(false, "Giao dịch không khớp lượt VietQR", bankCode, null, null);
    }

    private record Payment(String id, String clanId, String eventId, String memberId, String owner, BigDecimal amount,
            String bankAccount, String allocations, Instant createdAt, String contributionId, String bankCode) {}
}
