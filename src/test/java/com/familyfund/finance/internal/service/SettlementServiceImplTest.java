package com.familyfund.finance.internal.service;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.storage.FileStorage;
import com.familyfund.core.storage.MediaException;
import com.familyfund.core.storage.MediaFileValidator;
import com.familyfund.core.storage.StorageRegistry;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.EventQueryService;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventSummaryDto;
import com.familyfund.event.api.dto.EventTaskSummaryDto;
import com.familyfund.event.api.dto.TaskStatus;
import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import com.familyfund.finance.internal.dto.request.ConfirmSettlementBalanceRequest;
import com.familyfund.finance.internal.dto.request.ReconcileSettlementRequest;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@Tag("unit")
class SettlementServiceImplTest {

    @Mock
    private AdvanceVoucherRepository advanceVoucherRepository;

    @Mock
    private ExpenseSettlementVoucherRepository expenseSettlementVoucherRepository;

    @Mock
    private SettlementVoucherIdGenerator settlementVoucherIdGenerator;

    @Mock
    private EventQueryService eventQueryService;

    @Mock
    private GenealogyQueryService genealogyQueryService;

    @Mock
    private IdentityRoleCommandService identityRoleCommandService;

    @Mock
    private NotificationService notificationService;

    @Mock
    private CurrentUserProvider currentUserProvider;

    @Mock
    private StorageRegistry storageRegistry;

    @Mock
    private FileStorage storage;

    @Mock
    private MediaFileValidator mediaFileValidator;

    @InjectMocks
    private SettlementServiceImpl service;

    private static final String CLAN_ID = "CLN_TEST";
    private static final String EVENT_ID = "EVT_01";
    private static final String TASK_ID = "TSK_01";
    private static final String RECIPIENT_MEMBER_ID = "MEM_RECIPIENT";
    private static final String TREASURER_MEMBER_ID = "MEM_TREASURER";
    private static final String TREASURER_ACCOUNT_ID = "ACC_TREASURER";
    private static final String RECIPIENT_ACCOUNT_ID = "ACC_RECIPIENT";
    private static final String VOUCHER_ID = "ADV_TEST_01";
    private static final String SETTLEMENT_ID = "STL_TEST_01";

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private AdvanceVoucher createDisbursedVoucher() {
        return AdvanceVoucher.builder()
                .advanceVoucherId(VOUCHER_ID)
                .taskId(TASK_ID)
                .clanId(CLAN_ID)
                .recipientMemberId(RECIPIENT_MEMBER_ID)
                .advanceAmount(new BigDecimal("10000000.00"))
                .receivedDate(Instant.now().minus(2, ChronoUnit.DAYS))
                .settlementDeadline(Instant.now().plus(5, ChronoUnit.DAYS))
                .status(AdvanceVoucherStatus.ChuaTatToan)
                .treasurerAccountId(TREASURER_ACCOUNT_ID)
                .createdByAccountId("ACC_CREATOR")
                .createdAt(Instant.now().minus(2, ChronoUnit.DAYS))
                .updatedAt(Instant.now().minus(2, ChronoUnit.DAYS))
                .build();
    }

    private EventTaskSummaryDto createTaskSummary() {
        return new EventTaskSummaryDto(
                TASK_ID,
                EVENT_ID,
                CLAN_ID,
                "Mua sắm lễ vật",
                new BigDecimal("12000000.00"),
                Instant.now().plus(5, ChronoUnit.DAYS),
                TaskStatus.InProgress,
                RECIPIENT_MEMBER_ID,
                null
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"8000000", "10000000", "12000000"})
    void reconcileSettlement_ClosesOnlyAnExactMatch(String actualExpense) {
        AdvanceVoucher voucher = createDisbursedVoucher();
        voucher.setStatus(AdvanceVoucherStatus.ChoDoiSoat);
        var settlement = ExpenseSettlementVoucher.builder()
                .settlementVoucherId(SETTLEMENT_ID)
                .advanceVoucherId(VOUCHER_ID)
                .status(ExpenseSettlementStatus.ChoDoiSoat)
                .invoiceAttachmentUrl("https://example.com/receipts/actual.pdf")
                .build();
        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(createTaskSummary()));
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        when(expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID)).thenReturn(Optional.of(settlement));
        when(expenseSettlementVoucherRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(advanceVoucherRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        BigDecimal actual = new BigDecimal(actualExpense);
        assertThatThrownBy(() -> service.reconcileSettlement(new ReconcileSettlementRequest(VOUCHER_ID, actual, null)))
                .hasMessageContaining("tải tệp");
        String key = CLAN_ID + "/" + VOUCHER_ID + "/actual.pdf";
        settlement.setInvoiceAttachmentUrl("CHUNG_TU_CHI/" + key);
        when(storageRegistry.isConfigured()).thenReturn(true);
        when(storageRegistry.current()).thenReturn(storage);
        when(storage.open("CHUNG_TU_CHI", key)).thenReturn(new ByteArrayInputStream(new byte[]{1, 2}));
        var approved = service.reconcileSettlement(new ReconcileSettlementRequest(VOUCHER_ID, actual, null));
        assertThat(approved.differenceAmount()).isEqualByComparingTo(actual.subtract(voucher.getAdvanceAmount()));
        if (actual.compareTo(voucher.getAdvanceAmount()) == 0) {
            assertThat(approved.settlementStatus()).isEqualTo(ExpenseSettlementStatus.Settled);
            assertThat(approved.advanceVoucherStatus()).isEqualTo(AdvanceVoucherStatus.DaTatToan);
            assertThat(approved.settledAt()).isNotNull();
        } else {
            assertThat(approved.settlementStatus()).isEqualTo(ExpenseSettlementStatus.Valid);
            assertThat(approved.advanceVoucherStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
            assertThat(approved.settledAt()).isNull();
            var completed = service.confirmSettlementBalance(
                    new ConfirmSettlementBalanceRequest(VOUCHER_ID, null, null, null));
            assertThat(completed.settlementStatus()).isEqualTo(ExpenseSettlementStatus.Settled);
            assertThat(completed.advanceVoucherStatus()).isEqualTo(AdvanceVoucherStatus.DaTatToan);
            assertThat(completed.settledAt()).isNotNull();
        }
    }

    @Test
    void needsExplanation_RequiresNewReceiptBeforeReturningToReview() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        voucher.setStatus(AdvanceVoucherStatus.ChoDoiSoat);
        String oldReceipt = "https://example.com/old.jpg";
        String newReceipt = "https://example.com/new.jpg";
        var rejected = ExpenseSettlementVoucher.builder()
                .settlementVoucherId(SETTLEMENT_ID)
                .advanceVoucherId(VOUCHER_ID)
                .status(ExpenseSettlementStatus.NeedsExplanation)
                .invoiceAttachmentUrl(oldReceipt)
                .rejectionReason("Ảnh mờ")
                .build();
        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(createTaskSummary()));
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        when(expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID)).thenReturn(Optional.of(rejected));

        assertThatThrownBy(() -> service.reconcileSettlement(
                new ReconcileSettlementRequest(VOUCHER_ID, voucher.getAdvanceAmount(), null)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("gửi lại chứng từ");
        assertThatThrownBy(() -> service.submitReceipts(
                new SubmitReceiptsRequest(VOUCHER_ID, voucher.getAdvanceAmount(), null, oldReceipt, List.of())))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("chứng từ mới");
        verify(expenseSettlementVoucherRepository, never()).save(any());

        when(expenseSettlementVoucherRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(advanceVoucherRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var submitted = service.submitReceipts(
                new SubmitReceiptsRequest(VOUCHER_ID, voucher.getAdvanceAmount(), null,
                        oldReceipt + ";" + newReceipt, List.of()));
        assertThat(submitted.settlementStatus()).isEqualTo(ExpenseSettlementStatus.ChoDoiSoat);
        assertThat(submitted.invoiceAttachmentUrl()).isEqualTo(newReceipt);
        assertThat(submitted.rejectionReason()).isNull();
    }

    @Test
    @DisplayName("US-54: Nộp chứng từ thành công bởi người nhận - Tính đúng differenceAmount (Chi thêm) và chuyển sang ChoDoiSoat")
    void submitReceipts_Success_ExpenseExceedsAdvance() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of(RECIPIENT_MEMBER_ID));
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of(RECIPIENT_ACCOUNT_ID));

        when(expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID)).thenReturn(Optional.empty());
        when(settlementVoucherIdGenerator.generate()).thenReturn(SETTLEMENT_ID);
        when(expenseSettlementVoucherRepository.existsById(SETTLEMENT_ID)).thenReturn(false);

        when(expenseSettlementVoucherRepository.save(any(ExpenseSettlementVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(advanceVoucherRepository.save(any(AdvanceVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        when(eventQueryService.findTreasurerMemberIds(EVENT_ID)).thenReturn(Set.of(TREASURER_MEMBER_ID));
        when(identityRoleCommandService.findAccountsByMemberIds(Set.of(TREASURER_MEMBER_ID)))
                .thenReturn(Map.of(TREASURER_MEMBER_ID, new AccountSummaryDto(TREASURER_ACCOUNT_ID, TREASURER_MEMBER_ID, "0988777666", "treasurer@family.vn", "Active", Set.of())));
        when(genealogyQueryService.findMemberSummary(RECIPIENT_MEMBER_ID))
                .thenReturn(Optional.of(new MemberSummaryDto(RECIPIENT_MEMBER_ID, "Nguyễn Văn Nhận", CLAN_ID, "BR_01")));
        when(eventQueryService.findEventSummary(EVENT_ID))
                .thenReturn(Optional.of(new EventSummaryDto(EVENT_ID, CLAN_ID, "Lễ Giỗ Tổ", com.familyfund.event.api.dto.EventStatus.Ongoing, Instant.now())));

        byte[] receiptBytes = {1, 2, 3};
        MockMultipartFile receiptFile = new MockMultipartFile(
                "files", "receipt_invoice.jpg", "image/jpeg", receiptBytes);
        when(mediaFileValidator.validate(receiptFile, false)).thenReturn(
                new MediaFileValidator.Validated(receiptBytes, "image/jpeg", "jpg", "receipt_invoice.jpg", "checksum"));
        when(storageRegistry.isConfigured()).thenReturn(true);
        when(storageRegistry.current()).thenReturn(storage);

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID,
                new BigDecimal("12500000.00"), // Thực chi > Tạm ứng 10tr -> Chi thêm 2.5tr
                "Đã mua đủ đồ lễ và phát sinh thêm 2 mâm chay",
                null,
                List.of(receiptFile)
        );

        SettlementResponse response = service.submitReceipts(request);

        assertThat(response).isNotNull();
        assertThat(response.settlementVoucherId()).isEqualTo(SETTLEMENT_ID);
        assertThat(response.advanceVoucherId()).isEqualTo(VOUCHER_ID);
        assertThat(response.advanceAmount()).isEqualByComparingTo(new BigDecimal("10000000.00"));
        assertThat(response.actualExpenseAmount()).isEqualByComparingTo(new BigDecimal("12500000.00"));
        assertThat(response.differenceAmount()).isEqualByComparingTo(new BigDecimal("2500000.00")); // > 0
        assertThat(response.advanceVoucherStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
        assertThat(response.settlementStatus()).isEqualTo(ExpenseSettlementStatus.ChoDoiSoat);
        assertThat(response.invoiceAttachmentUrl()).contains("CHUNG_TU_CHI");
        verify(storage).put(eq("CHUNG_TU_CHI"), startsWith(CLAN_ID + "/" + VOUCHER_ID + "/"),
                eq(receiptBytes), eq("image/jpeg"));

        // Verify voucher status transitioned to ChoDoiSoat
        assertThat(voucher.getStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);

        // Verify notification was sent to treasurer with Category Finance
        ArgumentCaptor<NotificationCommand> notifCaptor = ArgumentCaptor.forClass(NotificationCommand.class);
        verify(notificationService, atLeastOnce()).notify(notifCaptor.capture());
        NotificationCommand sentCmd = notifCaptor.getValue();
        assertThat(sentCmd.category()).isEqualTo(NotificationCategory.Finance);
        assertThat(sentCmd.referenceType()).isEqualTo("SETTLEMENT_VOUCHER");
        assertThat(sentCmd.title()).contains("Chứng từ quyết toán mới đã nộp");
        assertThat(sentCmd.recipientAccountId()).isEqualTo(TREASURER_ACCOUNT_ID);
    }

    @Test
    void submitReceipts_DoesNotSaveWhenStorageIsUnavailable() {
        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(createDisbursedVoucher()));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(createTaskSummary()));
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of(RECIPIENT_MEMBER_ID));
        var file = new MockMultipartFile("files", "receipt.png", "image/png", new byte[]{1});
        var request = new SubmitReceiptsRequest(VOUCHER_ID, BigDecimal.ONE, null, null, List.of(file));

        assertThatThrownBy(() -> service.submitReceipts(request)).isInstanceOf(MediaException.class);
        verify(expenseSettlementVoucherRepository, never()).save(any());
    }

    @Test
    void downloadReceipt_OpensOnlyTheStoredObjectForTheCurrentClanAndVoucher() throws Exception {
        String fileName = "12345678-0012-4abc-8000-0123456789ab.png";
        String objectKey = CLAN_ID + "/" + VOUCHER_ID + "/" + fileName;
        var settlement = ExpenseSettlementVoucher.builder()
                .clanId(CLAN_ID).advanceVoucherId(VOUCHER_ID)
                .invoiceAttachmentUrl("https://example.com/receipt.jpg, CHUNG_TU_CHI/" + objectKey)
                .build();
        when(expenseSettlementVoucherRepository.findBySettlementVoucherIdAndClanId(SETTLEMENT_ID, CLAN_ID))
                .thenReturn(Optional.of(settlement));
        when(storageRegistry.isConfigured()).thenReturn(true);
        when(storageRegistry.current()).thenReturn(storage);
        when(storage.open("CHUNG_TU_CHI", objectKey)).thenReturn(new ByteArrayInputStream(new byte[]{1, 2}));

        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        var receipt = service.downloadReceipt(SETTLEMENT_ID, fileName);
        assertThat(receipt.mimeType()).isEqualTo("image/png");
        assertThat(receipt.stream().readAllBytes()).containsExactly(1, 2);

        settlement.setInvoiceAttachmentUrl("CHUNG_TU_CHI/OTHER_CLAN/" + VOUCHER_ID + "/" + fileName);
        assertThatThrownBy(() -> service.downloadReceipt(SETTLEMENT_ID, fileName)).isInstanceOf(MediaException.class);
        verify(storage).open("CHUNG_TU_CHI", objectKey);
    }

    @Test
    @DisplayName("US-54: Nộp chứng từ thành công khi thực chi ít hơn tạm ứng - differenceAmount âm (Hoàn trả)")
    void submitReceipts_Success_ExpenseLessThanAdvance() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of("ACC_HEAD"));

        when(expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID)).thenReturn(Optional.empty());
        when(settlementVoucherIdGenerator.generate()).thenReturn(SETTLEMENT_ID);
        when(expenseSettlementVoucherRepository.existsById(SETTLEMENT_ID)).thenReturn(false);

        when(expenseSettlementVoucherRepository.save(any(ExpenseSettlementVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(advanceVoucherRepository.save(any(AdvanceVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID,
                new BigDecimal("8000000.00"), // Thực chi 8tr < Tạm ứng 10tr -> Hoàn trả -2tr
                "Chi tiêu tiết kiệm, còn thừa 2 triệu hoàn lại quỹ",
                "https://storage.familyfund.vn/receipts/r1.jpg"
        );

        SettlementResponse response = service.submitReceipts(request);

        assertThat(response.actualExpenseAmount()).isEqualByComparingTo(new BigDecimal("8000000.00"));
        assertThat(response.differenceAmount()).isEqualByComparingTo(new BigDecimal("-2000000.00"));
        assertThat(response.advanceVoucherStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
        assertThat(response.settlementStatus()).isEqualTo(ExpenseSettlementStatus.ChoDoiSoat);
        assertThat(voucher.getStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
    }

    @Test
    @DisplayName("US-54: Nộp chứng từ cho phiếu tạm ứng đang Quá Hạn (QuaHan) thành công chuyển sang ChoDoiSoat")
    void submitReceipts_Success_WhenVoucherIsOverdue() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        voucher.setStatus(AdvanceVoucherStatus.QuaHan); // Trạng thái Quá hạn
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of("ACC_ADMIN"));

        when(expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID)).thenReturn(Optional.empty());
        when(settlementVoucherIdGenerator.generate()).thenReturn(SETTLEMENT_ID);
        when(expenseSettlementVoucherRepository.existsById(SETTLEMENT_ID)).thenReturn(false);

        when(expenseSettlementVoucherRepository.save(any(ExpenseSettlementVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(advanceVoucherRepository.save(any(AdvanceVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID,
                new BigDecimal("10000000.00"),
                "Nộp bù chứng từ sau khi quá hạn",
                "https://example.com/receipts/receipt.jpg"
        );

        SettlementResponse response = service.submitReceipts(request);

        assertThat(response.advanceVoucherStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
        assertThat(response.differenceAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(voucher.getStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
    }

    @Test
    @DisplayName("US-54: Cập nhật chứng từ khi đã có bản ghi quyết toán trước đó (chưa tất toán)")
    void submitReceipts_UpdatesExistingSettlement() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        voucher.setStatus(AdvanceVoucherStatus.ChoDoiSoat);
        EventTaskSummaryDto task = createTaskSummary();

        ExpenseSettlementVoucher existingSettlement = ExpenseSettlementVoucher.builder()
                .settlementVoucherId(SETTLEMENT_ID)
                .advanceVoucherId(VOUCHER_ID)
                .clanId(CLAN_ID)
                .actualExpenseAmount(new BigDecimal("9000000.00"))
                .differenceAmount(new BigDecimal("-1000000.00"))
                .status(ExpenseSettlementStatus.ChoDoiSoat)
                .build();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of("ACC_ADMIN"));

        when(expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID)).thenReturn(Optional.of(existingSettlement));
        when(expenseSettlementVoucherRepository.save(any(ExpenseSettlementVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(advanceVoucherRepository.save(any(AdvanceVoucher.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID,
                new BigDecimal("10500000.00"), // Cập nhật lại số tiền
                "Bổ sung hóa đơn nước ngọt",
                "https://example.com/receipts/new_receipt.jpg"
        );

        SettlementResponse response = service.submitReceipts(request);

        assertThat(response.actualExpenseAmount()).isEqualByComparingTo(new BigDecimal("10500000.00"));
        assertThat(response.differenceAmount()).isEqualByComparingTo(new BigDecimal("500000.00"));
        assertThat(existingSettlement.getActualExpenseAmount()).isEqualByComparingTo(new BigDecimal("10500000.00"));
    }

    @Test
    @DisplayName("US-54: Từ chối nộp chứng từ nếu phiếu tạm ứng chưa được giao tiền (ChoGiaoTien)")
    void submitReceipts_FailsWhenVoucherNotDisbursed() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        voucher.setStatus(AdvanceVoucherStatus.ChoGiaoTien); // Chưa giao tiền
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID, new BigDecimal("5000000.00"), null, null
        );

        assertThatThrownBy(() -> service.submitReceipts(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("chưa được giao tiền");
    }

    @Test
    @DisplayName("US-54: Từ chối nộp chứng từ nếu phiếu tạm ứng đã được tất toán (DaTatToan)")
    void submitReceipts_FailsWhenVoucherAlreadySettled() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        voucher.setStatus(AdvanceVoucherStatus.DaTatToan); // Đã tất toán
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID, new BigDecimal("5000000.00"), null, null
        );

        assertThatThrownBy(() -> service.submitReceipts(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("đã được tất toán");
    }

    @Test
    @DisplayName("US-54: Từ chối nộp chứng từ khi sự kiện đã đóng (Closed)")
    void submitReceipts_FailsWhenEventIsClosed() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(true);

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID, new BigDecimal("5000000.00"), null, null
        );

        assertThatThrownBy(() -> service.submitReceipts(request))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("sự kiện đã đóng");
    }

    @Test
    @DisplayName("US-54: Người dùng không phải người nhận và không thuộc BTC bị từ chối quyền")
    void submitReceipts_AccessDeniedForUnauthorizedUser() {
        AdvanceVoucher voucher = createDisbursedVoucher();
        EventTaskSummaryDto task = createTaskSummary();

        when(advanceVoucherRepository.findForSettlementUpdate(VOUCHER_ID)).thenReturn(Optional.of(voucher));
        when(eventQueryService.findTaskSummary(TASK_ID)).thenReturn(Optional.of(task));
        when(eventQueryService.isEventClosed(EVENT_ID)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.currentMemberId()).thenReturn(Optional.of("STRANGER_MEMBER"));
        when(eventQueryService.getActiveWriteRolesInEvent(EVENT_ID, "STRANGER_MEMBER")).thenReturn(Set.of());

        SubmitReceiptsRequest request = new SubmitReceiptsRequest(
                VOUCHER_ID, new BigDecimal("5000000.00"), null, null
        );

        assertThatThrownBy(() -> service.submitReceipts(request))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Chỉ người nhận tiền tạm ứng hoặc Ban tổ chức sự kiện");
    }
}
