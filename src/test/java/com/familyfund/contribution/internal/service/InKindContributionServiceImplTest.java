package com.familyfund.contribution.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.api.dto.ConversionMethod;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.internal.dto.request.MemberAllocationRequest;
import com.familyfund.contribution.internal.dto.request.ProcessInKindLifecycleRequest;
import com.familyfund.contribution.internal.dto.request.RecordInKindContributionRequest;
import com.familyfund.contribution.internal.dto.response.InKindContributionDetailResponse;
import com.familyfund.contribution.internal.dto.response.InKindElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.response.ProcessInKindLifecycleResponse;
import com.familyfund.contribution.internal.entity.*;
import com.familyfund.contribution.internal.repository.*;
import com.familyfund.contribution.internal.security.ContributionSecurity;
import com.familyfund.contribution.internal.util.AssetIdGenerator;
import com.familyfund.contribution.internal.util.ContributionIdGenerator;
import com.familyfund.contribution.internal.util.ReceiptNumberGenerator;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class InKindContributionServiceImplTest {

    @Mock
    private ContributionRepository contributionRepository;

    @Mock
    private InKindContributionRepository inKindContributionRepository;

    @Mock
    private ContributionMemberDetailRepository contributionMemberDetailRepository;

    @Mock
    private EventItemBenchmarkRepository benchmarkRepository;

    @Mock
    private ClanAssetRepository clanAssetRepository;

    @Mock
    private ContributionIdGenerator contributionIdGenerator;

    @Mock
    private ReceiptNumberGenerator receiptNumberGenerator;

    @Mock
    private AssetIdGenerator assetIdGenerator;

    @Mock
    private GenealogyQueryService genealogyQueryService;

    @Mock
    private EventQueryService eventQueryService;

    @Mock
    private CurrentUserProvider currentUserProvider;

    @Mock
    private ContributionSecurity contributionSecurity;

    @InjectMocks
    private InKindContributionServiceImpl inKindContributionService;

    private static final String CLAN_ID = "CLAN_01";
    private static final String EVENT_ID = "EVT_001";
    private static final String PAYER_ID = "MEM_001";
    private static final String RECEIVER_ACC_ID = "ACC_TREASURER";

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);
        lenient().when(currentUserProvider.hasAuthority(any())).thenReturn(true);
        lenient().when(contributionSecurity.canReadContribution(anyString())).thenReturn(true);
        lenient().when(contributionSecurity.isMemberScopedRead()).thenReturn(false);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("Should successfully record in-kind contribution with single payer and issue receipt")
    void recordInKindContribution_singlePayer_success() {
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Bộ lư đồng tam sự",
                BigDecimal.ONE,
                "bộ",
                new BigDecimal("15000000"),
                ConversionMethod.Agreement,
                new BigDecimal("15000000"),
                null,
                null,
                null
        );

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");

        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECEIVER_ACC_ID));
        when(contributionIdGenerator.generate()).thenReturn("CTB12345678");
        when(receiptNumberGenerator.generate()).thenReturn("PT-20261031-123456");
        when(contributionRepository.existsById(anyString())).thenReturn(false);
        when(inKindContributionRepository.existsByReceiptNumber(anyString())).thenReturn(false);

        InKindElectronicReceiptResponse response = inKindContributionService.recordInKindContribution(request);

        assertThat(response).isNotNull();
        assertThat(response.receiptNumber()).isEqualTo("PT-20261031-123456");
        assertThat(response.contributionId()).isEqualTo("CTB12345678");
        assertThat(response.itemName()).isEqualTo("Bộ lư đồng tam sự");
        assertThat(response.quantity()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(response.unit()).isEqualTo("bộ");
        assertThat(response.convertedMonetaryValue()).isEqualByComparingTo(new BigDecimal("15000000"));
        assertThat(response.conversionMethod()).isEqualTo(ConversionMethod.Agreement);
        assertThat(response.processingStatus()).isEqualTo(InKindProcessingStatus.Pending);
        assertThat(response.allocations()).hasSize(1);
        assertThat(response.allocations().get(0).memberId()).isEqualTo(PAYER_ID);

        verify(contributionRepository).save(any(Contribution.class));
        verify(inKindContributionRepository).save(any(InKindContribution.class));
        verify(contributionMemberDetailRepository).saveAll(any());
    }

    @Test
    @DisplayName("Should successfully record in-kind contribution with BtcBenchmark and match unit price * quantity")
    void recordInKindContribution_btcBenchmark_success() {
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Heo quay",
                new BigDecimal("2.0"),
                "con",
                BigDecimal.ZERO,
                ConversionMethod.BtcBenchmark,
                new BigDecimal("7000000"),
                "BMK_001",
                null,
                null
        );

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");
        EventItemBenchmark benchmark = EventItemBenchmark.builder()
                .benchmarkId("BMK_001")
                .eventId(EVENT_ID)
                .clanId(CLAN_ID)
                .itemName("Heo quay")
                .unit("con")
                .unitPrice(new BigDecimal("3500000"))
                .build();

        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECEIVER_ACC_ID));
        when(benchmarkRepository.findByBenchmarkIdAndEventId("BMK_001", EVENT_ID)).thenReturn(Optional.of(benchmark));
        when(contributionIdGenerator.generate()).thenReturn("CTB12345678");
        when(receiptNumberGenerator.generate()).thenReturn("PT-20261031-123456");

        InKindElectronicReceiptResponse response = inKindContributionService.recordInKindContribution(request);

        assertThat(response.convertedMonetaryValue()).isEqualByComparingTo(new BigDecimal("7000000"));
        assertThat(response.conversionMethod()).isEqualTo(ConversionMethod.BtcBenchmark);
    }

    @Test
    @DisplayName("Should throw BusinessRuleException when conversion method is BtcBenchmark but benchmarkId is null")
    void recordInKindContribution_btcBenchmark_nullBenchmarkId_throwsBusinessRuleException() {
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Heo quay",
                new BigDecimal("2.0"),
                "con",
                BigDecimal.ZERO,
                ConversionMethod.BtcBenchmark,
                new BigDecimal("7000000"),
                null,
                null,
                null
        );

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");

        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECEIVER_ACC_ID));

        assertThatThrownBy(() -> inKindContributionService.recordInKindContribution(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Benchmark ID is required when conversion method is BtcBenchmark");
    }

    @Test
    @DisplayName("Should throw BusinessRuleException when converted value does not match benchmark unit price * quantity")
    void recordInKindContribution_btcBenchmark_mismatchedValue_throwsBusinessRuleException() {
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Heo quay",
                new BigDecimal("2.0"),
                "con",
                BigDecimal.ZERO,
                ConversionMethod.BtcBenchmark,
                new BigDecimal("8000000"), // Mismatched: 2 * 3.5m = 7m
                "BMK_001",
                null,
                null
        );

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");
        EventItemBenchmark benchmark = EventItemBenchmark.builder()
                .benchmarkId("BMK_001")
                .eventId(EVENT_ID)
                .clanId(CLAN_ID)
                .itemName("Heo quay")
                .unit("con")
                .unitPrice(new BigDecimal("3500000"))
                .build();

        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECEIVER_ACC_ID));
        when(benchmarkRepository.findByBenchmarkIdAndEventId("BMK_001", EVENT_ID)).thenReturn(Optional.of(benchmark));

        assertThatThrownBy(() -> inKindContributionService.recordInKindContribution(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("does not match benchmark unit price");
    }

    @Test
    @DisplayName("Should successfully record in-kind contribution with Invoice and multiple allocations")
    void recordInKindContribution_invoiceWithAllocations_success() {
        String member2 = "MEM_002";
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Mâm hoa quả nhập khẩu",
                new BigDecimal("1.0"),
                "mâm",
                new BigDecimal("2000000"),
                ConversionMethod.Invoice,
                new BigDecimal("2000000"),
                null,
                "HĐ-888999",
                List.of(
                        new MemberAllocationRequest(PAYER_ID, new BigDecimal("1200000")),
                        new MemberAllocationRequest(member2, new BigDecimal("800000"))
                )
        );

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");
        MemberSummaryDto member2Summary = new MemberSummaryDto(member2, "Nguyễn Văn B", CLAN_ID, "Chi 1");

        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(genealogyQueryService.findMemberSummary(member2)).thenReturn(Optional.of(member2Summary));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECEIVER_ACC_ID));
        when(contributionIdGenerator.generate()).thenReturn("CTB12345678");
        when(receiptNumberGenerator.generate()).thenReturn("PT-20261031-123456");

        InKindElectronicReceiptResponse response = inKindContributionService.recordInKindContribution(request);

        assertThat(response.allocations()).hasSize(2);
        assertThat(response.conversionMethod()).isEqualTo(ConversionMethod.Invoice);
    }

    @Test
    @DisplayName("Should throw BusinessRuleException when total allocated does not match converted monetary value")
    void recordInKindContribution_allocationSumMismatch_throwsBusinessRuleException() {
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Heo quay",
                BigDecimal.ONE,
                "con",
                BigDecimal.ZERO,
                ConversionMethod.Agreement,
                new BigDecimal("3000000"),
                null,
                null,
                List.of(
                        new MemberAllocationRequest(PAYER_ID, new BigDecimal("1000000")),
                        new MemberAllocationRequest("MEM_002", new BigDecimal("1500000")) // Sum = 2.5m != 3.0m
                )
        );

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");

        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECEIVER_ACC_ID));

        assertThatThrownBy(() -> inKindContributionService.recordInKindContribution(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("does not match converted monetary value");
    }

    @Test
    @DisplayName("Should throw BusinessRuleException when recording contribution for a closed event")
    void recordInKindContribution_closedEvent_throwsBusinessRuleException() {
        RecordInKindContributionRequest request = new RecordInKindContributionRequest(
                EVENT_ID,
                PAYER_ID,
                "Lư hương",
                BigDecimal.ONE,
                "cái",
                BigDecimal.ZERO,
                ConversionMethod.Agreement,
                new BigDecimal("1000000"),
                null,
                null,
                null
        );

        EventSummaryDto closedEvent = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Closed, Instant.now());
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(closedEvent));

        assertThatThrownBy(() -> inKindContributionService.recordInKindContribution(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Cannot record contribution for a closed event");
    }

    @Test
    @DisplayName("Should retrieve receipt by receipt number successfully")
    void getReceiptByReceiptNumber_success() {
        String receiptNumber = "PT-20261031-123456";
        String contributionId = "CTB_001";

        InKindContribution inKind = InKindContribution.builder()
                .contributionId(contributionId)
                .itemName("Đỉnh đồng")
                .quantity(BigDecimal.ONE)
                .unit("chiếc")
                .conversionMethod(ConversionMethod.Agreement)
                .convertedMonetaryValue(new BigDecimal("10000000"))
                .processingStatus(InKindProcessingStatus.Pending)
                .receiptNumber(receiptNumber)
                .build();

        Contribution contribution = Contribution.builder()
                .contributionId(contributionId)
                .eventId(EVENT_ID)
                .payerMemberId(PAYER_ID)
                .receiverAccountId(RECEIVER_ACC_ID)
                .contributionType(ContributionType.InKind)
                .totalMonetaryValue(new BigDecimal("10000000"))
                .contributionDate(Instant.now())
                .build();

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        MemberSummaryDto payerSummary = new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1");

        when(inKindContributionRepository.findByReceiptNumber(receiptNumber)).thenReturn(Optional.of(inKind));
        when(contributionRepository.findById(contributionId)).thenReturn(Optional.of(contribution));
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(payerSummary));
        when(contributionMemberDetailRepository.findAllByContributionId(contributionId)).thenReturn(List.of(
                ContributionMemberDetail.builder().contributionId(contributionId).memberId(PAYER_ID).recordedAmount(new BigDecimal("10000000")).build()
        ));

        InKindElectronicReceiptResponse response = inKindContributionService.getReceiptByReceiptNumber(receiptNumber);

        assertThat(response).isNotNull();
        assertThat(response.receiptNumber()).isEqualTo(receiptNumber);
        assertThat(response.itemName()).isEqualTo("Đỉnh đồng");
    }

    @Test
    @DisplayName("Should successfully process lifecycle to Consumed (TieuHao)")
    void processLifecycle_consumed_success() {
        String contributionId = "CTB_001";
        InKindContribution inKind = InKindContribution.builder()
                .contributionId(contributionId)
                .itemName("Heo quay")
                .quantity(BigDecimal.ONE)
                .unit("con")
                .conversionMethod(ConversionMethod.BtcBenchmark)
                .convertedMonetaryValue(new BigDecimal("3500000"))
                .processingStatus(InKindProcessingStatus.Pending)
                .receiptNumber("PT-001")
                .build();

        Contribution contribution = Contribution.builder()
                .contributionId(contributionId)
                .eventId(EVENT_ID)
                .payerMemberId(PAYER_ID)
                .receiverAccountId(RECEIVER_ACC_ID)
                .build();

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());

        when(inKindContributionRepository.findForLifecycleUpdate(contributionId)).thenReturn(Optional.of(inKind));
        when(contributionRepository.findById(contributionId)).thenReturn(Optional.of(contribution));
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));

        ProcessInKindLifecycleRequest request = new ProcessInKindLifecycleRequest(
                InKindProcessingStatus.Consumed,
                "Hạ cỗ thụ lộc liên hoan",
                null, null, null, null, null
        );

        ProcessInKindLifecycleResponse response = inKindContributionService.processLifecycle(contributionId, request);

        assertThat(response.processingStatus()).isEqualTo(InKindProcessingStatus.Consumed);
        assertThat(response.asset()).isNull();
        verify(inKindContributionRepository).save(inKind);
    }

    @Test
    @DisplayName("Should successfully process lifecycle to AddedToCommonAssets and create ClanAsset")
    void processLifecycle_addedToCommonAssets_createsClanAsset_success() {
        String contributionId = "CTB_001";
        InKindContribution inKind = InKindContribution.builder()
                .contributionId(contributionId)
                .itemName("Bộ đỉnh đồng tam sự")
                .quantity(BigDecimal.ONE)
                .unit("bộ")
                .conversionMethod(ConversionMethod.Agreement)
                .convertedMonetaryValue(new BigDecimal("15000000"))
                .processingStatus(InKindProcessingStatus.Pending)
                .receiptNumber("PT-001")
                .build();

        Contribution contribution = Contribution.builder()
                .contributionId(contributionId)
                .eventId(EVENT_ID)
                .payerMemberId(PAYER_ID)
                .receiverAccountId(RECEIVER_ACC_ID)
                .build();

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ended, Instant.now());

        when(inKindContributionRepository.findForLifecycleUpdate(contributionId)).thenReturn(Optional.of(inKind));
        when(contributionRepository.findById(contributionId)).thenReturn(Optional.of(contribution));
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));
        when(clanAssetRepository.findByOriginContributionId(contributionId)).thenReturn(List.of());
        when(assetIdGenerator.generate()).thenReturn("AST12345678");
        when(clanAssetRepository.existsById("AST12345678")).thenReturn(false);
        when(clanAssetRepository.save(any(ClanAsset.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ProcessInKindLifecycleRequest request = new ProcessInKindLifecycleRequest(
                InKindProcessingStatus.AddedToCommonAssets,
                "Lưu trữ tại gian chính điện",
                "Bộ đỉnh đồng tam sự",
                1,
                "bộ",
                new BigDecimal("15000000"),
                "Gian chính điện Từ đường dòng họ"
        );

        ProcessInKindLifecycleResponse response = inKindContributionService.processLifecycle(contributionId, request);

        assertThat(response.processingStatus()).isEqualTo(InKindProcessingStatus.AddedToCommonAssets);
        assertThat(response.asset()).isNotNull();
        assertThat(response.asset().assetId()).isEqualTo("AST12345678");
        assertThat(response.asset().storageLocation()).isEqualTo("Gian chính điện Từ đường dòng họ");
        assertThat(response.asset().assessedValue()).isEqualByComparingTo(new BigDecimal("15000000"));

        verify(clanAssetRepository).save(any(ClanAsset.class));
        verify(inKindContributionRepository).save(inKind);
    }

    @Test
    @DisplayName("Should throw BusinessRuleException when transitioning lifecycle on closed event")
    void processLifecycle_closedEvent_throwsBusinessRuleException() {
        String contributionId = "CTB_001";
        InKindContribution inKind = InKindContribution.builder()
                .contributionId(contributionId)
                .processingStatus(InKindProcessingStatus.Pending)
                .build();

        Contribution contribution = Contribution.builder()
                .contributionId(contributionId)
                .eventId(EVENT_ID)
                .build();

        EventSummaryDto closedEvent = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Closed, Instant.now());

        when(inKindContributionRepository.findForLifecycleUpdate(contributionId)).thenReturn(Optional.of(inKind));
        when(contributionRepository.findById(contributionId)).thenReturn(Optional.of(contribution));
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(closedEvent));

        ProcessInKindLifecycleRequest request = new ProcessInKindLifecycleRequest(
                InKindProcessingStatus.Consumed, null, null, null, null, null, null
        );

        assertThatThrownBy(() -> inKindContributionService.processLifecycle(contributionId, request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Cannot modify lifecycle of contribution for a closed event");
    }

    @Test
    @DisplayName("Should throw BusinessRuleException when transitioning lifecycle to Pending")
    void processLifecycle_pendingTargetStatus_throwsBusinessRuleException() {
        String contributionId = "CTB_001";
        InKindContribution inKind = InKindContribution.builder()
                .contributionId(contributionId)
                .processingStatus(InKindProcessingStatus.Pending)
                .build();

        Contribution contribution = Contribution.builder()
                .contributionId(contributionId)
                .eventId(EVENT_ID)
                .build();

        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());

        when(inKindContributionRepository.findForLifecycleUpdate(contributionId)).thenReturn(Optional.of(inKind));
        when(contributionRepository.findById(contributionId)).thenReturn(Optional.of(contribution));
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));

        ProcessInKindLifecycleRequest request = new ProcessInKindLifecycleRequest(
                InKindProcessingStatus.Pending, null, null, null, null, null, null
        );

        assertThatThrownBy(() -> inKindContributionService.processLifecycle(contributionId, request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Cannot transition contribution status back to Pending");
    }

    @Test
    @DisplayName("Should retrieve in-kind contributions for an event")
    void getInKindContributionsByEvent_success() {
        EventSummaryDto eventSummary = new EventSummaryDto(EVENT_ID, CLAN_ID, "Giỗ Tổ 2026", EventStatus.Ongoing, Instant.now());
        when(eventQueryService.findEventSummary(EVENT_ID)).thenReturn(Optional.of(eventSummary));

        InKindContribution ikc = InKindContribution.builder()
                .contributionId("CTB_001")
                .itemName("Heo quay")
                .quantity(BigDecimal.ONE)
                .unit("con")
                .conversionMethod(ConversionMethod.BtcBenchmark)
                .convertedMonetaryValue(new BigDecimal("3500000"))
                .processingStatus(InKindProcessingStatus.Pending)
                .receiptNumber("PT-001")
                .build();

        Contribution c = Contribution.builder()
                .contributionId("CTB_001")
                .eventId(EVENT_ID)
                .payerMemberId(PAYER_ID)
                .receiverAccountId(RECEIVER_ACC_ID)
                .contributionDate(Instant.now())
                .build();

        when(inKindContributionRepository.findByEventIdAndStatus(EVENT_ID, null)).thenReturn(List.of(ikc));
        when(contributionRepository.findAllById(List.of("CTB_001"))).thenReturn(List.of(c));
        when(genealogyQueryService.findMemberSummary(PAYER_ID)).thenReturn(Optional.of(new MemberSummaryDto(PAYER_ID, "Nguyễn Văn A", CLAN_ID, "Chi 1")));
        when(contributionMemberDetailRepository.findAllByContributionIdIn(List.of("CTB_001"))).thenReturn(List.of());

        List<InKindContributionDetailResponse> list = inKindContributionService.getInKindContributionsByEvent(EVENT_ID, null);

        assertThat(list).hasSize(1);
        assertThat(list.get(0).itemName()).isEqualTo("Heo quay");
    }
}
