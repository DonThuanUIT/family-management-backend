package com.familyfund.finance.internal.service;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.finance.api.ImmutableLedgerCommandService;
import com.familyfund.finance.api.dto.LedgerTransactionType;
import com.familyfund.finance.internal.entity.ImmutableLedger;
import com.familyfund.finance.internal.repository.ImmutableLedgerRepository;
import com.familyfund.finance.internal.util.ImmutableLedgerHashCalculator;
import com.familyfund.finance.internal.util.LedgerTransactionIdGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Implementation of {@link ImmutableLedgerCommandService} managing immutable ledger audit entries (US-58).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImmutableLedgerCommandServiceImpl implements ImmutableLedgerCommandService {

    private final ImmutableLedgerRepository immutableLedgerRepository;
    private final LedgerTransactionIdGenerator ledgerTransactionIdGenerator;
    private final ImmutableLedgerHashCalculator ledgerHashCalculator;
    private final CurrentUserProvider currentUserProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String recordSurplusTransfer(String eventId, String clanId, BigDecimal surplusAmount,
                                        String description, String approvedByAccountId) {
        if (surplusAmount == null || surplusAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessRuleException("Số tiền thặng dư kết chuyển phải lớn hơn 0");
        }

        immutableLedgerRepository.acquireClanLedgerLock(clanId);
        LedgerTransactionType transactionType = LedgerTransactionType.SurplusTransfer;
        Optional<ImmutableLedger> existing = immutableLedgerRepository
                .findFirstByClanIdAndEventIdAndTransactionTypeOrderByCreatedAtDescTransactionIdDesc(
                        clanId, eventId, transactionType);
        if (existing.isPresent()) {
            log.warn("Sự kiện {} đã được kết chuyển thặng dư vào sổ cái trước đó (TX: {})",
                    eventId, existing.get().getTransactionId());
            return existing.get().getTransactionId();
        }

        String creatorAccountId = currentUserProvider.currentAccountId().orElse(approvedByAccountId != null ? approvedByAccountId : "SYSTEM");
        String finalApprovedBy = (approvedByAccountId != null && !approvedByAccountId.isBlank())
                ? approvedByAccountId : creatorAccountId;

        // 1. Lấy bản ghi sổ cái gần nhất của dòng họ để tính running_balance và chuỗi băm hash chaining
        Optional<ImmutableLedger> latestLedgerOpt = immutableLedgerRepository
                .findFirstByClanIdOrderByCreatedAtDescTransactionIdDesc(clanId);

        BigDecimal previousBalance = latestLedgerOpt
                .map(ImmutableLedger::getRunningBalance)
                .orElse(BigDecimal.ZERO);
        BigDecimal newRunningBalance = previousBalance.add(surplusAmount);

        String previousHash = latestLedgerOpt
                .map(ImmutableLedger::getRecordHash)
                .orElse(ImmutableLedgerHashCalculator.GENESIS_HASH);

        String transactionId = generateUniqueTransactionId();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant createdAt = latestLedgerOpt.map(ImmutableLedger::getCreatedAt)
                .filter(lastCreatedAt -> !now.isAfter(lastCreatedAt))
                .map(lastCreatedAt -> lastCreatedAt.plus(1, ChronoUnit.MICROS))
                .orElse(now);
        String entryDescription = description != null && !description.isBlank()
                ? description.trim()
                : "Kết chuyển thặng dư sau khi khóa sổ sự kiện " + eventId;

        // 2. Tính toán chuỗi băm SHA-256 bảo đảm tính bất biến (Audit Trail Chaining)
        String recordHash = ledgerHashCalculator.computeRecordHash(
                previousHash, transactionId, clanId, eventId, null, null, null,
                transactionType, surplusAmount, newRunningBalance, entryDescription,
                creatorAccountId, finalApprovedBy, createdAt);

        // 3. Khởi tạo và lưu bản ghi bất biến (Chỉ ghi / Insert-Only)
        ImmutableLedger ledgerEntry = ImmutableLedger.builder()
                .transactionId(transactionId)
                .clanId(clanId)
                .eventId(eventId)
                .transactionType(transactionType)
                .amount(surplusAmount)
                .runningBalance(newRunningBalance)
                .description(entryDescription)
                .createdByAccountId(creatorAccountId)
                .approvedByAccountId(finalApprovedBy)
                .previousHash(previousHash)
                .recordHash(recordHash)
                .createdAt(createdAt)
                .build();

        ImmutableLedger saved = immutableLedgerRepository.saveAndFlush(ledgerEntry);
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
}
