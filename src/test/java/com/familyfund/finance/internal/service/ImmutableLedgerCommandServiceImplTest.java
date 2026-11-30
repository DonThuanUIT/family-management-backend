package com.familyfund.finance.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.finance.api.dto.LedgerTransactionType;
import com.familyfund.finance.internal.entity.ImmutableLedger;
import com.familyfund.finance.internal.repository.ImmutableLedgerRepository;
import com.familyfund.finance.internal.util.ImmutableLedgerHashCalculator;
import com.familyfund.finance.internal.util.LedgerTransactionIdGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class ImmutableLedgerCommandServiceImplTest {

    @Mock
    private ImmutableLedgerRepository ledgerRepository;
    @Mock
    private LedgerTransactionIdGenerator idGenerator;
    @Mock
    private CurrentUserProvider currentUserProvider;

    @Test
    void surplusTransferAppendsEntryToExistingLedgerChain() {
        String clanId = "CLAN_1";
        String eventId = "EVT_1";
        String transactionId = "TX-20261128-00000001";
        String previousHash = "a".repeat(64);
        Instant latestCreatedAt = Instant.now().plusSeconds(60);
        ImmutableLedger latest = ImmutableLedger.builder()
                .runningBalance(new BigDecimal("100.00"))
                .recordHash(previousHash)
                .createdAt(latestCreatedAt)
                .build();
        ImmutableLedgerHashCalculator hashCalculator = new ImmutableLedgerHashCalculator();
        var service = new ImmutableLedgerCommandServiceImpl(
                ledgerRepository, idGenerator, hashCalculator, currentUserProvider);
        when(ledgerRepository.findFirstByClanIdOrderByCreatedAtDescTransactionIdDesc(clanId))
                .thenReturn(Optional.of(latest));
        when(idGenerator.generate()).thenReturn(transactionId);
        when(ledgerRepository.saveAndFlush(any(ImmutableLedger.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        String result = service.recordSurplusTransfer(
                eventId, clanId, new BigDecimal("25.00"), "Event surplus", "ACC_1");

        var entryCaptor = ArgumentCaptor.forClass(ImmutableLedger.class);
        var calls = inOrder(ledgerRepository);
        calls.verify(ledgerRepository).acquireClanLedgerLock(clanId);
        calls.verify(ledgerRepository)
                .findFirstByClanIdAndEventIdAndTransactionTypeOrderByCreatedAtDescTransactionIdDesc(
                        clanId, eventId, LedgerTransactionType.SurplusTransfer);
        calls.verify(ledgerRepository).saveAndFlush(entryCaptor.capture());
        ImmutableLedger entry = entryCaptor.getValue();
        assertThat(result).isEqualTo(transactionId);
        assertThat(entry.getPreviousHash()).isEqualTo(previousHash);
        assertThat(entry.getRunningBalance()).isEqualByComparingTo("125.00");
        assertThat(entry.getCreatedAt()).isAfter(latestCreatedAt);
        assertThat(hashCalculator.verifyRecordHash(entry, previousHash)).isTrue();
    }
}
