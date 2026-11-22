package com.familyfund.finance.internal.service;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.finance.api.ImmutableLedgerCommandService;
import com.familyfund.finance.internal.entity.ImmutableLedger;
import com.familyfund.finance.internal.repository.ImmutableLedgerRepository;
import com.familyfund.finance.internal.util.LedgerTransactionIdGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Implementation of {@link ImmutableLedgerCommandService} managing immutable ledger audit entries (US-58).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImmutableLedgerCommandServiceImpl implements ImmutableLedgerCommandService {

    public static final String TYPE_SURPLUS_TRANSFER = "SurplusTransfer";
    private static final String GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000";

    private final ImmutableLedgerRepository immutableLedgerRepository;
    private final LedgerTransactionIdGenerator ledgerTransactionIdGenerator;
    private final CurrentUserProvider currentUserProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String recordSurplusTransfer(String eventId, String clanId, BigDecimal surplusAmount,
                                        String description, String approvedByAccountId) {
        if (surplusAmount == null || surplusAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleException("Số tiền thặng dư kết chuyển phải lớn hơn 0");
        }

        // Kiểm tra tránh kết chuyển trùng lặp cho cùng một sự kiện
        Optional<ImmutableLedger> existing = immutableLedgerRepository.findByEventIdAndTransactionType(eventId, TYPE_SURPLUS_TRANSFER);
        if (existing.isPresent()) {
            log.warn("Sự kiện {} đã được kết chuyển thặng dư vào sổ cái trước đó (TX: {})",
                    eventId, existing.get().getTransactionId());
            return existing.get().getTransactionId();
        }

        String creatorAccountId = currentUserProvider.currentAccountId().orElse(approvedByAccountId != null ? approvedByAccountId : "SYSTEM");
        String finalApprovedBy = (approvedByAccountId != null && !approvedByAccountId.isBlank())
                ? approvedByAccountId : creatorAccountId;

        // 1. Lấy bản ghi sổ cái gần nhất của dòng họ để tính running_balance và chuỗi băm hash chaining
        Optional<ImmutableLedger> latestLedgerOpt = immutableLedgerRepository.findLatestByClanId(clanId);

        BigDecimal previousBalance = latestLedgerOpt
                .map(ImmutableLedger::getRunningBalance)
                .orElse(BigDecimal.ZERO);
        BigDecimal newRunningBalance = previousBalance.add(surplusAmount);

        String previousHash = latestLedgerOpt
                .map(ImmutableLedger::getRecordHash)
                .orElse(GENESIS_HASH);

        String transactionId = generateUniqueTransactionId();
        Instant now = Instant.now();

        // 2. Tính toán chuỗi băm SHA-256 bảo đảm tính bất biến (Audit Trail Chaining)
        String hashPayload = previousHash + ":" + transactionId + ":" + clanId + ":" + eventId + ":"
                + TYPE_SURPLUS_TRANSFER + ":" + surplusAmount + ":" + newRunningBalance + ":" + now.toEpochMilli();
        String recordHash = computeSha256(hashPayload);

        // 3. Khởi tạo và lưu bản ghi bất biến (Chỉ ghi / Insert-Only)
        ImmutableLedger ledgerEntry = ImmutableLedger.builder()
                .transactionId(transactionId)
                .clanId(clanId)
                .eventId(eventId)
                .transactionType(TYPE_SURPLUS_TRANSFER)
                .amount(surplusAmount)
                .runningBalance(newRunningBalance)
                .description(description != null && !description.isBlank()
                        ? description.trim()
                        : "Kết chuyển thặng dư sau khi khóa sổ sự kiện " + eventId)
                .createdByAccountId(creatorAccountId)
                .approvedByAccountId(finalApprovedBy)
                .recordHash(recordHash)
                .createdAt(now)
                .build();

        ImmutableLedger saved = immutableLedgerRepository.save(ledgerEntry);
        log.info("US-58: Đã kết chuyển tự động thặng dư {} đ từ sự kiện {} vào sổ cái bất biến (TX: {}, số dư Quỹ chung mới: {} đ)",
                surplusAmount, eventId, saved.getTransactionId(), newRunningBalance);

        return saved.getTransactionId();
    }

    private String generateUniqueTransactionId() {
        for (int i = 0; i < 5; i++) {
            String candidate = ledgerTransactionIdGenerator.generate();
            if (!immutableLedgerRepository.existsById(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Không thể sinh mã giao dịch sổ cái duy nhất sau 5 lần thử");
    }

    private String computeSha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Thuật toán SHA-256 không khả dụng trong môi trường runtime", e);
        }
    }
}
