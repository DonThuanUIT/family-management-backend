package com.familyfund.contribution.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.contribution.internal.dto.request.GenerateVietQrRequest;
import com.familyfund.contribution.internal.dto.request.MemberAllocationRequest;
import com.familyfund.contribution.internal.dto.request.VietQrWebhookPayload;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.storage.MediaFileValidator;
import com.familyfund.core.storage.StorageRegistry;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.ClanBankingInfoDto;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class VietQrServiceImplTest {
    @Mock private CashContributionService cash;
    @Mock private CashContributionRepository receipts;
    @Mock private EventQueryService events;
    @Mock private GenealogyQueryService genealogy;
    @Mock private CurrentUserProvider user;
    @Mock private JdbcClient jdbc;
    @Mock private JdbcClient.StatementSpec statement;
    @Mock private MediaFileValidator mediaFileValidator;
    @Mock private StorageRegistry storageRegistry;

    private VietQrServiceImpl service;

    @BeforeEach
    void setup() {
        TenantContext.setClanId("CLAN");
        service = new VietQrServiceImpl(
                cash, receipts, events, genealogy, user, jdbc, new ObjectMapper(), mediaFileValidator, storageRegistry);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void equalAmountsGetDifferentReferencesAndPreserveAllocations() {
        stubPayerAndEvent(EventStatus.Draft);
        when(genealogy.getClanBankingInfo("CLAN")).thenReturn(Optional.of(
                new ClanBankingInfoDto("CLAN", "Family", "970436", "Vietcombank", "123456789", "Family", "compact2")));
        when(jdbc.sql(any())).thenReturn(statement);
        when(statement.param(any(String.class), any())).thenReturn(statement);
        var amount = new BigDecimal("500000");
        var request = new GenerateVietQrRequest("EVT", "MEM", amount, null,
                List.of(new MemberAllocationRequest("MEM", amount)));

        var first = service.generateVietQr(request);
        var second = service.generateVietQr(request);

        assertThat(first.paymentId()).matches("FFQ[A-F0-9]{24}").isNotEqualTo(second.paymentId());
        assertThat(first.transferContent()).isEqualTo("SEVQR " + first.paymentId());
        assertThat(first.qrCodeUrl()).contains("addInfo=SEVQR+" + first.paymentId());
        verify(statement, times(2)).param(eq("allocations"), argThat(
                (Object value) -> value.toString().contains("MEM") && value.toString().contains("500000")));
        verify(statement, times(2)).update();
    }

    @Test
    void rejectsClosedEventBeforeCreatingPayment() {
        when(user.currentAccountId()).thenReturn(Optional.of("ACC"));
        when(events.findEventSummary("EVT")).thenReturn(Optional.of(
                new EventSummaryDto("EVT", "CLAN", "Event", EventStatus.Closed, Instant.now())));

        assertThatThrownBy(() -> service.generateVietQr(
                new GenerateVietQrRequest("EVT", "MEM", new BigDecimal("500000"), null)))
                .isInstanceOf(BusinessRuleException.class);
        verifyNoInteractions(jdbc);
    }

    @Test
    void ignoresWebhookWithoutSpecificPaymentReference() {
        var response = service.processPaymentWebhook(new VietQrWebhookPayload(
                "Test", null, "123456789", null, "Legacy transfer", "in", new BigDecimal("500000"), "TX1"));

        assertThat(response.success()).isFalse();
        verifyNoInteractions(jdbc, cash);
    }

    private void stubPayerAndEvent(EventStatus status) {
        when(user.currentAccountId()).thenReturn(Optional.of("ACC"));
        when(user.currentMemberId()).thenReturn(Optional.of("MEM"));
        when(events.findEventSummary("EVT")).thenReturn(Optional.of(
                new EventSummaryDto("EVT", "CLAN", "Event", status, Instant.now())));
        when(genealogy.findMemberSummary("MEM")).thenReturn(Optional.of(
                new MemberSummaryDto("MEM", "Member", "CLAN", "BRANCH")));
    }
}
