package com.familyfund.finance.internal;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.security.MemberLinkedPrincipal;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.entity.EventPersonnel;
import com.familyfund.event.internal.entity.EventPersonnelId;
import com.familyfund.event.internal.entity.EventTask;
import com.familyfund.event.internal.repository.EventPersonnelRepository;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.EventTaskRepository;
import com.familyfund.finance.api.dto.AdvanceVoucherStatus;
import com.familyfund.finance.api.dto.ExpenseSettlementStatus;
import com.familyfund.finance.internal.entity.AdvanceVoucher;
import com.familyfund.finance.internal.entity.ExpenseSettlementVoucher;
import com.familyfund.finance.internal.repository.AdvanceVoucherRepository;
import com.familyfund.finance.internal.repository.ExpenseSettlementVoucherRepository;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class SettlementIntegrationTest {

    private static final String CLAN_ID = "CLN_US54_IT";
    private static final String EVENT_ID = "EVT_US54_IT";
    private static final String TASK_ID = "TSK_US54_IT";
    private static final String BRANCH_ID = "BR_US54_IT";

    private static final String MEMBER_TREASURER = "MEM_US54_TREAS";
    private static final String ACCOUNT_TREASURER = "ACC_US54_TREAS";

    private static final String MEMBER_RECIPIENT = "MEM_US54_RECIP";
    private static final String ACCOUNT_RECIPIENT = "ACC_US54_RECIP";

    private static final String VOUCHER_ID = "ADV_US54_01";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private com.familyfund.core.storage.SupabaseStorageAdapter storageAdapter;

    @Autowired
    private ClanRepository clanRepository;

    @Autowired
    private FamilyBranchRepository branchRepository;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private UserAccountRepository userAccountRepository;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private EventTaskRepository eventTaskRepository;

    @Autowired
    private EventPersonnelRepository eventPersonnelRepository;

    @Autowired
    private AdvanceVoucherRepository advanceVoucherRepository;

    @Autowired
    private ExpenseSettlementVoucherRepository expenseSettlementVoucherRepository;

    private record Principal(String getAccountId, String getMemberId) implements MemberLinkedPrincipal {}

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);

        when(storageAdapter.provider()).thenReturn("SUPABASE");
        doNothing().when(storageAdapter).put(anyString(), anyString(), any(byte[].class), anyString());

        // 1. Clan & Branch
        clanRepository.save(Clan.builder().clanId(CLAN_ID).clanName("Dòng họ US54").build());

        FamilyBranch branch = branchRepository.save(FamilyBranch.builder()
                .branchId(BRANCH_ID).clanId(CLAN_ID).branchName("Chi chính").generationLevel(1).build());

        // 2. Members & Accounts
        Member treasurerMember = memberRepository.save(Member.builder()
                .memberId(MEMBER_TREASURER).branch(branch).fullName("Thủ Quỹ US54").gender("Female")
                .generation(2).status("Living").build());

        userAccountRepository.save(UserAccount.builder()
                .accountId(ACCOUNT_TREASURER).memberId(treasurerMember.getMemberId()).phoneNumber("0977111222")
                .email("treasurer.us54@family.vn").passwordHash("hash").accountStatus(AccountStatus.Active).build());

        Member recipientMember = memberRepository.save(Member.builder()
                .memberId(MEMBER_RECIPIENT).branch(branch).fullName("Người Nhận US54").gender("Male")
                .generation(2).status("Living").build());

        userAccountRepository.save(UserAccount.builder()
                .accountId(ACCOUNT_RECIPIENT).memberId(recipientMember.getMemberId()).phoneNumber("0977333444")
                .email("recipient.us54@family.vn").passwordHash("hash").accountStatus(AccountStatus.Active).build());

        // 3. Event & Task
        Event event = Event.builder()
                .eventId(EVENT_ID).clanId(CLAN_ID).eventName("Đại lễ họ US54")
                .eventDatetime(Instant.now().plus(10, ChronoUnit.DAYS))
                .location("Từ đường họ Nguyễn")
                .status(EventStatus.Ongoing).createdBy(ACCOUNT_TREASURER).build();
        eventRepository.save(event);

        EventTask task = EventTask.builder()
                .taskId(TASK_ID).eventId(EVENT_ID).taskName("Đặt tiệc sự kiện")
                .advanceBudget(new BigDecimal("20000000.00"))
                .deadline(Instant.now().plus(7, ChronoUnit.DAYS))
                .status(com.familyfund.event.api.dto.TaskStatus.InProgress)
                .assignedMemberId(MEMBER_RECIPIENT).createdBy(ACCOUNT_TREASURER).build();
        eventTaskRepository.save(task);

        // 4. Personnel: EventTreasurer
        eventPersonnelRepository.save(EventPersonnel.builder()
                .eventId(EVENT_ID).memberId(MEMBER_TREASURER).eventRole(EventRole.EventTreasurer).isReadOnly(false).build());

        // 5. Advance Voucher (status: ChuaTatToan)
        AdvanceVoucher voucher = AdvanceVoucher.builder()
                .advanceVoucherId(VOUCHER_ID)
                .taskId(TASK_ID)
                .clanId(CLAN_ID)
                .recipientMemberId(MEMBER_RECIPIENT)
                .advanceAmount(new BigDecimal("10000000.00"))
                .receivedDate(Instant.now().minus(2, ChronoUnit.DAYS))
                .settlementDeadline(Instant.now().plus(5, ChronoUnit.DAYS))
                .status(AdvanceVoucherStatus.ChuaTatToan)
                .treasurerAccountId(ACCOUNT_TREASURER)
                .disbursedAt(Instant.now().minus(2, ChronoUnit.DAYS))
                .createdByAccountId(ACCOUNT_TREASURER)
                .build();
        advanceVoucherRepository.save(voucher);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private Authentication createAuth(String accountId, String memberId, String... roles) {
        List<SimpleGrantedAuthority> authorities = Arrays.stream(roles)
                .map(r -> new SimpleGrantedAuthority("ROLE_" + r))
                .toList();
        return new UsernamePasswordAuthenticationToken(new Principal(accountId, memberId), "N/A", authorities);
    }

    @Test
    @DisplayName("US-54 E2E: Nộp chứng từ quyết toán (JSON) thành công - Cập nhật ChoDoiSoat và lưu ExpenseSettlementVoucher")
    void shouldSubmitReceiptsJsonSuccessfullyAndTransitionToChoDoiSoat() throws Exception {
        Authentication recipientAuth = createAuth(ACCOUNT_RECIPIENT, MEMBER_RECIPIENT, "MEMBER");

        String requestBody = """
                {
                    "advanceVoucherId": "ADV_US54_01",
                    "actualExpenseAmount": 12000000.00,
                    "expenseNotes": "Chi thêm 2 triệu do mua thêm hoa quả",
                    "invoiceAttachmentUrl": "https://receipts.example.invalid/CHUNG_TU_CHI/CLN_US54_IT/ADV_US54_01/receipt.jpg"
                }
                """;

        mockMvc.perform(post("/api/settlements/submit-receipts")
                        .with(authentication(recipientAuth))
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.advanceVoucherId", is(VOUCHER_ID)))
                .andExpect(jsonPath("$.data.advanceAmount", is(10000000.00)))
                .andExpect(jsonPath("$.data.actualExpenseAmount", is(12000000.00)))
                .andExpect(jsonPath("$.data.differenceAmount", is(2000000.00)))
                .andExpect(jsonPath("$.data.advanceVoucherStatus", is("ChoDoiSoat")))
                .andExpect(jsonPath("$.data.settlementStatus", is("ChoDoiSoat")));

        // Verify database state: AdvanceVoucher transitioned to ChoDoiSoat
        AdvanceVoucher updatedVoucher = advanceVoucherRepository.findById(VOUCHER_ID).orElseThrow();
        assertThat(updatedVoucher.getStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);

        // Verify database state: ExpenseSettlementVoucher created
        ExpenseSettlementVoucher settlement = expenseSettlementVoucherRepository.findByAdvanceVoucherId(VOUCHER_ID).orElseThrow();
        assertThat(settlement.getActualExpenseAmount()).isEqualByComparingTo(new BigDecimal("12000000.00"));
        assertThat(settlement.getDifferenceAmount()).isEqualByComparingTo(new BigDecimal("2000000.00"));
        assertThat(settlement.getStatus()).isEqualTo(ExpenseSettlementStatus.ChoDoiSoat);
        assertThat(settlement.getInvoiceAttachmentUrl()).contains("CHUNG_TU_CHI");
    }

    @Test
    @DisplayName("US-54 E2E: Nộp chứng từ quyết toán (Multipart file upload) thành công vào CHUNG_TU_CHI")
    void shouldSubmitReceiptsMultipartSuccessfully() throws Exception {
        Authentication recipientAuth = createAuth(ACCOUNT_RECIPIENT, MEMBER_RECIPIENT, "MEMBER");

        ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "jpg", jpegOut);
        MockMultipartFile file = new MockMultipartFile(
                "files",
                "hoa_don_thuc_chi.jpg",
                MediaType.IMAGE_JPEG_VALUE,
                jpegOut.toByteArray()
        );

        mockMvc.perform(multipart("/api/v1/settlements/submit-receipts")
                        .file(file)
                        .with(authentication(recipientAuth))
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID)
                        .param("advanceVoucherId", VOUCHER_ID)
                        .param("actualExpenseAmount", "9500000.00")
                        .param("expenseNotes", "Tiết kiệm được 500k hoàn lại"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.advanceVoucherId", is(VOUCHER_ID)))
                .andExpect(jsonPath("$.data.advanceAmount", is(10000000.00)))
                .andExpect(jsonPath("$.data.actualExpenseAmount", is(9500000.00)))
                .andExpect(jsonPath("$.data.differenceAmount", is(-500000.00)))
                .andExpect(jsonPath("$.data.advanceVoucherStatus", is("ChoDoiSoat")))
                .andExpect(jsonPath("$.data.settlementStatus", is("ChoDoiSoat")))
                .andExpect(jsonPath("$.data.invoiceAttachmentUrl").value(org.hamcrest.Matchers.containsString("CHUNG_TU_CHI")));

        AdvanceVoucher updatedVoucher = advanceVoucherRepository.findById(VOUCHER_ID).orElseThrow();
        assertThat(updatedVoucher.getStatus()).isEqualTo(AdvanceVoucherStatus.ChoDoiSoat);
    }

    @Test
    @DisplayName("US-54 E2E: Tra cứu phiếu quyết toán theo advanceVoucherId")
    void shouldGetSettlementByAdvanceVoucherId() throws Exception {
        Authentication auth = createAuth(ACCOUNT_RECIPIENT, MEMBER_RECIPIENT, "MEMBER");

        ExpenseSettlementVoucher settlement = ExpenseSettlementVoucher.builder()
                .settlementVoucherId("STL_US54_01")
                .advanceVoucherId(VOUCHER_ID)
                .clanId(CLAN_ID)
                .actualExpenseAmount(new BigDecimal("10000000.00"))
                .differenceAmount(BigDecimal.ZERO)
                .status(ExpenseSettlementStatus.ChoDoiSoat)
                .build();
        expenseSettlementVoucherRepository.save(settlement);

        mockMvc.perform(get("/api/settlements/by-advance/" + VOUCHER_ID)
                        .with(authentication(auth))
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.settlementVoucherId", is("STL_US54_01")))
                .andExpect(jsonPath("$.data.advanceVoucherId", is(VOUCHER_ID)));
    }
}
