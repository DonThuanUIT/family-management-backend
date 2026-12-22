package com.familyfund.finance;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.dto.response.ElectronicReceiptResponse;
import com.familyfund.contribution.internal.dto.request.ProcessInKindLifecycleRequest;
import com.familyfund.contribution.internal.dto.request.ReconcileContributionRequest;
import com.familyfund.contribution.internal.entity.CashContribution;
import com.familyfund.contribution.internal.entity.Contribution;
import com.familyfund.contribution.internal.entity.InKindContribution;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.contribution.internal.repository.ClanAssetRepository;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository;
import com.familyfund.contribution.internal.repository.ContributionRepository;
import com.familyfund.contribution.internal.repository.EventItemBenchmarkRepository;
import com.familyfund.contribution.internal.repository.InKindContributionRepository;
import com.familyfund.contribution.internal.security.ContributionSecurity;
import com.familyfund.contribution.internal.service.CashContributionService;
import com.familyfund.contribution.internal.service.CashContributionServiceImpl;
import com.familyfund.contribution.internal.service.ContributionHistoryServiceImpl;
import com.familyfund.contribution.internal.service.InKindContributionService;
import com.familyfund.contribution.internal.service.InKindContributionServiceImpl;
import com.familyfund.contribution.internal.service.ReceiptPdfService;
import com.familyfund.contribution.internal.util.AssetIdGenerator;
import com.familyfund.contribution.internal.util.ContributionIdGenerator;
import com.familyfund.contribution.internal.util.ReceiptNumberGenerator;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.storage.FileStorage;
import com.familyfund.core.storage.MediaFileValidator;
import com.familyfund.core.storage.StorageProperties;
import com.familyfund.core.storage.StorageRegistry;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.api.dto.TaskStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.entity.EventPersonnel;
import com.familyfund.event.internal.entity.EventTask;
import com.familyfund.event.internal.mapper.RegistrationMapper;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.EventTaskRepository;
import com.familyfund.event.internal.repository.FamilyRegistrationRepository;
import com.familyfund.event.internal.service.EventQueryServiceImpl;
import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import com.familyfund.finance.api.dto.LedgerAdjustmentStatus;
import com.familyfund.finance.api.dto.LedgerTransactionType;
import com.familyfund.finance.internal.dto.request.CreateAdvanceVoucherRequest;
import com.familyfund.finance.internal.dto.request.ProposeLedgerAdjustmentRequest;
import com.familyfund.finance.internal.dto.request.SubmitReceiptsRequest;
import com.familyfund.finance.internal.entity.AdvanceVoucher;
import com.familyfund.finance.internal.entity.ExpenseSettlementVoucher;
import com.familyfund.finance.internal.entity.ImmutableLedger;
import com.familyfund.finance.internal.entity.LedgerAdjustmentRequest;
import com.familyfund.finance.internal.repository.AdvanceVoucherRepository;
import com.familyfund.finance.internal.repository.ExpenseSettlementVoucherRepository;
import com.familyfund.finance.internal.repository.ImmutableLedgerRepository;
import com.familyfund.finance.internal.repository.LedgerAdjustmentRequestRepository;
import com.familyfund.finance.internal.service.AdvanceVoucherServiceImpl;
import com.familyfund.finance.internal.service.LedgerAdjustmentServiceImpl;
import com.familyfund.finance.internal.service.LedgerEvidenceServiceImpl;
import com.familyfund.finance.internal.service.SettlementServiceImpl;
import com.familyfund.finance.internal.util.AdvanceVoucherIdGenerator;
import com.familyfund.finance.internal.util.ImmutableLedgerHashCalculator;
import com.familyfund.finance.internal.util.ImmutableLedgerIdGenerator;
import com.familyfund.finance.internal.util.LedgerAdjustmentRequestIdGenerator;
import com.familyfund.finance.internal.util.SettlementVoucherIdGenerator;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.identity.api.AccountPasswordVerificationService;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.notification.api.NotificationService;
import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S4-02: End-to-end service-layer verification using real {@link EventQueryServiceImpl}
 * where {@code EventTreasurer} and {@code HeadOfOrganizer} hold {@code isReadOnly = true}
 * assignments on a {@code Closed} event.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class ClosedEventReadAndAdjustmentFlowTest {

    private static final String CLAN_ID = "CLAN_TEST";
    private static final String EVENT_ID = "EVT_CLOSED_01";
    private static final String TASK_ID = "TSK_01";
    private static final String TX_ID = "LDG_SURPLUS_01";
    private static final String VOUCHER_ID = "ADV_01";
    private static final String SETTLEMENT_ID = "SET_01";
    private static final String CONTRIBUTION_ID = "CTB_01";
    private static final String RECEIPT_NUMBER = "PT-20260426-0001";
    private static final String MEMBER_ID = "MEM_CLOSED_ROLE";
    private static final String ACCOUNT_ID = "ACC_CLOSED_ROLE";

    private EventRepository eventRepository;
    private EventPersonnelRepository eventPersonnelRepository;
    private EventTaskRepository eventTaskRepository;
    private CurrentUserProvider currentUserProvider;
    private EventQueryServiceImpl eventQueryService;

    private ImmutableLedgerRepository immutableLedgerRepository;
    private LedgerAdjustmentRequestRepository adjustmentRequestRepository;
    private LedgerAdjustmentServiceImpl ledgerAdjustmentService;
    private LedgerEvidenceServiceImpl ledgerEvidenceService;

    private AdvanceVoucherRepository advanceVoucherRepository;
    private AdvanceVoucherServiceImpl advanceVoucherService;

    private ExpenseSettlementVoucherRepository settlementRepository;
    private SettlementServiceImpl settlementService;

    private ContributionRepository contributionRepository;
    private CashContributionRepository cashContributionRepository;
    private CashContributionServiceImpl cashContributionService;

    private InKindContributionRepository inKindContributionRepository;
    private InKindContributionServiceImpl inKindContributionService;

    private ContributionHistoryServiceImpl contributionHistoryService;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);

        eventRepository = mock(EventRepository.class);
        eventPersonnelRepository = mock(EventPersonnelRepository.class);
        eventTaskRepository = mock(EventTaskRepository.class);
        FamilyRegistrationRepository registrationRepository = mock(FamilyRegistrationRepository.class);
        RegistrationMapper registrationMapper = mock(RegistrationMapper.class);
        eventQueryService = new EventQueryServiceImpl(
                eventRepository, eventPersonnelRepository, registrationRepository, eventTaskRepository, registrationMapper);

        Event closedEvent = Event.builder()
                .eventId(EVENT_ID)
                .clanId(CLAN_ID)
                .eventName("Giỗ Tổ Đã Khóa Sổ")
                .status(EventStatus.Closed)
                .eventDatetime(Instant.parse("2026-04-26T08:00:00Z"))
                .build();
        EventTask task = EventTask.builder()
                .taskId(TASK_ID)
                .eventId(EVENT_ID)
                .taskName("Lễ vật đại tế")
                .status(TaskStatus.Completed)
                .advanceBudget(new BigDecimal("10000000.00"))
                .assignedMemberId("MEM_OTHER")
                .build();

        lenient().when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(closedEvent));
        lenient().when(eventTaskRepository.findById(TASK_ID)).thenReturn(Optional.of(task));

        currentUserProvider = mock(CurrentUserProvider.class);
        lenient().when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        lenient().when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        lenient().when(currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)).thenReturn(false);
        lenient().when(currentUserProvider.currentMemberId()).thenReturn(Optional.of(MEMBER_ID));
        lenient().when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(ACCOUNT_ID));

        GenealogyQueryService genealogyQueryService = mock(GenealogyQueryService.class);
        lenient().when(genealogyQueryService.getClanName(CLAN_ID)).thenReturn(Optional.of("Dòng họ Nguyễn"));
        IdentityRoleCommandService identityRoleCommandService = mock(IdentityRoleCommandService.class);
        NotificationService notificationService = mock(NotificationService.class);

        ImmutableLedger surplusTx = ImmutableLedger.builder()
                .transactionId(TX_ID)
                .clanId(CLAN_ID)
                .eventId(EVENT_ID)
                .transactionType(LedgerTransactionType.SurplusTransfer)
                .amount(new BigDecimal("25000000.00"))
                .runningBalance(new BigDecimal("125000000.00"))
                .description("Kết chuyển thặng dư sự kiện đã khóa sổ")
                .createdByAccountId("ACC_HEAD")
                .approvedByAccountId("ACC_HEAD")
                .recordHash("a".repeat(64))
                .createdAt(Instant.now())
                .build();

        immutableLedgerRepository = mock(ImmutableLedgerRepository.class);
        adjustmentRequestRepository = mock(LedgerAdjustmentRequestRepository.class);
        LedgerAdjustmentRequestIdGenerator reqIdGen = mock(LedgerAdjustmentRequestIdGenerator.class);
        lenient().when(immutableLedgerRepository.findById(TX_ID)).thenReturn(Optional.of(surplusTx));
        lenient().when(immutableLedgerRepository.findByTransactionIdAndClanId(TX_ID, CLAN_ID))
                .thenReturn(Optional.of(surplusTx));
        lenient().when(adjustmentRequestRepository.existsByOriginalTransactionIdAndApprovalStatus(
                TX_ID, LedgerAdjustmentStatus.Pending)).thenReturn(false);
        lenient().when(reqIdGen.generate()).thenReturn("LAR_CLOSED_01");
        lenient().when(adjustmentRequestRepository.existsById("LAR_CLOSED_01")).thenReturn(false);
        lenient().when(adjustmentRequestRepository.save(any(LedgerAdjustmentRequest.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(identityRoleCommandService.findActiveAccountsByClan(CLAN_ID)).thenReturn(List.of());

        ledgerAdjustmentService = new LedgerAdjustmentServiceImpl(
                adjustmentRequestRepository,
                immutableLedgerRepository,
                reqIdGen,
                mock(ImmutableLedgerIdGenerator.class),
                mock(ImmutableLedgerHashCalculator.class),
                eventQueryService,
                identityRoleCommandService,
                mock(AccountPasswordVerificationService.class),
                notificationService,
                currentUserProvider);

        StorageRegistry storageRegistry = mock(StorageRegistry.class);
        FileStorage fileStorage = mock(FileStorage.class);
        StorageProperties storageProperties = new StorageProperties();
        storageProperties.setBucket("test-bucket");
        lenient().when(storageRegistry.current()).thenReturn(fileStorage);

        ledgerEvidenceService = new LedgerEvidenceServiceImpl(
                storageRegistry,
                storageProperties,
                immutableLedgerRepository,
                eventQueryService,
                currentUserProvider);

        advanceVoucherRepository = mock(AdvanceVoucherRepository.class);
        AdvanceVoucher voucher = AdvanceVoucher.builder()
                .advanceVoucherId(VOUCHER_ID)
                .taskId(TASK_ID)
                .clanId(CLAN_ID)
                .recipientMemberId("MEM_OTHER")
                .advanceAmount(new BigDecimal("5000000.00"))
                .receivedDate(Instant.parse("2026-04-20T08:00:00Z"))
                .settlementDeadline(Instant.parse("2026-04-25T08:00:00Z"))
                .createdByAccountId("ACC_HEAD")
                .status(AdvanceVoucherStatus.ChoGiaoTien)
                .build();
        lenient().when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        lenient().when(advanceVoucherRepository.findById(VOUCHER_ID)).thenReturn(Optional.of(voucher));

        advanceVoucherService = new AdvanceVoucherServiceImpl(
                advanceVoucherRepository,
                mock(AdvanceVoucherIdGenerator.class),
                eventQueryService,
                genealogyQueryService,
                identityRoleCommandService,
                notificationService,
                currentUserProvider);

        settlementRepository = mock(ExpenseSettlementVoucherRepository.class);
        ExpenseSettlementVoucher settlement = ExpenseSettlementVoucher.builder()
                .settlementVoucherId(SETTLEMENT_ID)
                .advanceVoucherId(VOUCHER_ID)
                .clanId(CLAN_ID)
                .actualExpenseAmount(new BigDecimal("4800000.00"))
                .differenceAmount(new BigDecimal("200000.00"))
                .status(ExpenseSettlementStatus.Settled)
                .build();
        lenient().when(settlementRepository.findById(SETTLEMENT_ID)).thenReturn(Optional.of(settlement));

        settlementService = new SettlementServiceImpl(
                advanceVoucherRepository,
                settlementRepository,
                mock(SettlementVoucherIdGenerator.class),
                eventQueryService,
                genealogyQueryService,
                identityRoleCommandService,
                notificationService,
                currentUserProvider,
                storageRegistry,
                mock(MediaFileValidator.class));

        contributionRepository = mock(ContributionRepository.class);
        cashContributionRepository = mock(CashContributionRepository.class);
        inKindContributionRepository = mock(InKindContributionRepository.class);
        ContributionMemberDetailRepository detailRepository = mock(ContributionMemberDetailRepository.class);

        Contribution contribution = Contribution.builder()
                .contributionId(CONTRIBUTION_ID)
                .eventId(EVENT_ID)
                .payerMemberId("MEM_PAYER")
                .receiverAccountId("ACC_HEAD")
                .contributionType(ContributionType.Cash)
                .totalMonetaryValue(new BigDecimal("1000000.00"))
                .build();
        CashContribution cashContribution = CashContribution.builder()
                .contributionId(CONTRIBUTION_ID)
                .amount(new BigDecimal("1000000.00"))
                .paymentMethod(PaymentMethod.BankTransfer)
                .receiptNumber(RECEIPT_NUMBER)
                .isReconciled(false)
                .build();
        InKindContribution inKindContribution = InKindContribution.builder()
                .contributionId("CTB_IK_01")
                .processingStatus(InKindProcessingStatus.Pending)
                .build();
        Contribution inKindRoot = Contribution.builder()
                .contributionId("CTB_IK_01")
                .eventId(EVENT_ID)
                .payerMemberId("MEM_PAYER")
                .contributionType(ContributionType.InKind)
                .totalMonetaryValue(new BigDecimal("500000.00"))
                .build();

        lenient().when(contributionRepository.findById(CONTRIBUTION_ID)).thenReturn(Optional.of(contribution));
        lenient().when(cashContributionRepository.findById(CONTRIBUTION_ID)).thenReturn(Optional.of(cashContribution));
        lenient().when(cashContributionRepository.findUnreconciledBankTransfers(CLAN_ID, EVENT_ID)).thenReturn(List.of());
        lenient().when(cashContributionRepository.existsByReceiptNumber(RECEIPT_NUMBER)).thenReturn(true);

        lenient().when(inKindContributionRepository.findForLifecycleUpdate("CTB_IK_01")).thenReturn(Optional.of(inKindContribution));
        lenient().when(contributionRepository.findById("CTB_IK_01")).thenReturn(Optional.of(inKindRoot));
        lenient().when(inKindContributionRepository.findByEventIdAndStatus(eq(EVENT_ID), any())).thenReturn(List.of());

        CashContributionService cashServiceMock = mock(CashContributionService.class);
        lenient().when(cashServiceMock.getReceiptByReceiptNumber(RECEIPT_NUMBER)).thenReturn(
                new ElectronicReceiptResponse(
                        RECEIPT_NUMBER, CONTRIBUTION_ID, EVENT_ID, "Giỗ Tổ Đã Khóa Sổ",
                        "MEM_PAYER", "Người đóng góp", "ACC_HEAD",
                        new BigDecimal("1000000.00"), "Một triệu đồng",
                        PaymentMethod.BankTransfer, Instant.now(), List.of()));
        ReceiptPdfService receiptPdfService = mock(ReceiptPdfService.class);
        lenient().when(receiptPdfService.generateCashReceiptPdf(any(), anyString()))
                .thenReturn("%PDF-receipt".getBytes(StandardCharsets.UTF_8));

        cashContributionService = new CashContributionServiceImpl(
                contributionRepository,
                cashContributionRepository,
                detailRepository,
                mock(ContributionIdGenerator.class),
                mock(ReceiptNumberGenerator.class),
                genealogyQueryService,
                eventQueryService,
                currentUserProvider,
                mock(ContributionSecurity.class),
                identityRoleCommandService,
                notificationService);

        inKindContributionService = new InKindContributionServiceImpl(
                contributionRepository,
                inKindContributionRepository,
                detailRepository,
                mock(EventItemBenchmarkRepository.class),
                mock(ClanAssetRepository.class),
                mock(ContributionIdGenerator.class),
                mock(ReceiptNumberGenerator.class),
                mock(AssetIdGenerator.class),
                genealogyQueryService,
                eventQueryService,
                currentUserProvider,
                mock(ContributionSecurity.class));

        contributionHistoryService = new ContributionHistoryServiceImpl(
                contributionRepository,
                cashContributionRepository,
                inKindContributionRepository,
                detailRepository,
                cashServiceMock,
                mock(InKindContributionService.class),
                receiptPdfService,
                currentUserProvider,
                genealogyQueryService,
                eventQueryService);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @ParameterizedTest
    @EnumSource(value = EventRole.class, names = {"EventTreasurer", "HeadOfOrganizer"})
    @DisplayName("S4-02: Read-only roles on Closed event can read records & propose US-15 adjustment/evidence while writes remain blocked")
    void closedEventReadAndUs15AllowedWhileWritesBlocked(EventRole role) {
        when(eventPersonnelRepository.findAllByEventIdAndMemberId(EVENT_ID, MEMBER_ID))
                .thenReturn(List.of(EventPersonnel.builder()
                        .eventId(EVENT_ID)
                        .memberId(MEMBER_ID)
                        .eventRole(role)
                        .isReadOnly(true)
                        .build()));

        // 1. Read-only endpoints succeed despite isReadOnly = true
        assertThat(cashContributionService.getUnreconciledContributions(EVENT_ID)).isEmpty();
        assertThat(inKindContributionService.checkPendingInKindContributions(EVENT_ID).hasPendingItems()).isFalse();
        assertThat(contributionHistoryService.downloadReceiptPdf(RECEIPT_NUMBER)).isNotEmpty();
        assertThat(advanceVoucherService.getAdvanceVoucherById(VOUCHER_ID).advanceVoucherId()).isEqualTo(VOUCHER_ID);
        assertThat(settlementService.getSettlementById(SETTLEMENT_ID).settlementVoucherId()).isEqualTo(SETTLEMENT_ID);

        // 2. US-15 adjustment proposal & evidence upload succeed for Closed event SurplusTransfer
        var proposal = ledgerAdjustmentService.proposeAdjustment(new ProposeLedgerAdjustmentRequest(
                TX_ID,
                new BigDecimal("-500000.00"),
                "Điều chỉnh hóa đơn phát sinh sau khóa sổ",
                null));
        assertThat(proposal.requestId()).isEqualTo("LAR_CLOSED_01");
        assertThat(proposal.approvalStatus()).isEqualTo(LedgerAdjustmentStatus.Pending);

        MockMultipartFile pdfFile = new MockMultipartFile(
                "file", "bien-ban.pdf", "application/pdf", createValidPdfBytes());
        var evidence = ledgerEvidenceService.uploadEvidence(pdfFile, TX_ID);
        assertThat(evidence.evidenceUrl()).contains("/api/v1/ledger/evidence/");

        // 3. Write/mutation endpoints remain strictly blocked
        assertThatThrownBy(() -> cashContributionService.reconcileContribution(
                CONTRIBUTION_ID, new ReconcileContributionRequest("TXN_NEW", null, null)))
                .isInstanceOfAny(AccessDeniedException.class, BusinessRuleException.class);
        assertThatThrownBy(() -> inKindContributionService.processLifecycle(
                "CTB_IK_01", new ProcessInKindLifecycleRequest(
                        InKindProcessingStatus.Consumed, "note", null, null, null, null, null)))
                .isInstanceOfAny(AccessDeniedException.class, BusinessRuleException.class);
        assertThatThrownBy(() -> advanceVoucherService.createAdvanceVoucher(
                new CreateAdvanceVoucherRequest(null, TASK_ID, "MEM_OTHER",
                        new BigDecimal("1000000.00"), Instant.now(), Instant.now().plusSeconds(3600), null)))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> advanceVoucherService.confirmDisbursement(VOUCHER_ID, null))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> settlementService.submitReceipts(
                new SubmitReceiptsRequest(VOUCHER_ID, new BigDecimal("500000.00"), null, null)))
                .isInstanceOf(RuntimeException.class);
    }

    private byte[] createValidPdfBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document();
        PdfWriter.getInstance(document, out);
        document.open();
        document.add(new Paragraph("Closed event US-15 evidence"));
        document.close();
        return out.toByteArray();
    }
}
