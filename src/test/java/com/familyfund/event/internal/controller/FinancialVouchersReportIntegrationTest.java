package com.familyfund.event.internal.controller;

import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.EventTaskRepository;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse;
import com.familyfund.event.internal.service.EventService;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests of {@code GET /api/v1/reports/financial-vouchers} (US-70) over the real stack: the three-way native
 * UNION (advance / contribution / settlement), the derived settlement states and the revenue-expense balance.
 *
 * <p>One test pins the balance against the US-14 transparency report of the same event — the two reports must agree, and
 * this is the only place where a divergence between the two SQL paths would surface.</p>
 *
 * <p>Rows of other modules (advance/settlement vouchers live in {@code finance}) are inserted with native SQL, so the test
 * seeds the real tables without importing another module's entities.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class FinancialVouchersReportIntegrationTest {

    private static final String CLAN = "CLAN_70_IT";
    private static final String OTHER_CLAN = "CLAN_70_OTHER";
    private static final String PATH = "/api/v1/reports/financial-vouchers";
    private static final String HEAD_ACCOUNT = "ACC_70_HEAD";
    private static final String RECIPIENT = "MEM_70_RECIPIENT";
    private static final String DONOR = "MEM_70_DONOR";
    private static final String EVENT = "EVT_70_IT";

    @Autowired
    private MockMvc mockMvc;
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
    private EventService eventService;
    @Autowired
    private EntityManager entityManager;

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        clanRepository.save(Clan.builder().clanId(CLAN).clanName("Dòng họ US-70").build());
        clanRepository.save(Clan.builder().clanId(OTHER_CLAN).clanName("Dòng họ Khác US-70").build());

        FamilyBranch branch = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_70").clanId(CLAN).branchName("Chi Chính").generationLevel(1).build());
        Member recipient = memberRepository.save(Member.builder()
                .memberId(RECIPIENT).fullName("Lê Văn Nhận").gender("Male").generation(2).branch(branch).build());
        Member donor = memberRepository.save(Member.builder()
                .memberId(DONOR).fullName("Lê Thị Mai").gender("Female").generation(2).branch(branch).build());

        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(HEAD_ACCOUNT).memberId(RECIPIENT)
                .roles(java.util.Set.of(entityManager.getReference(com.familyfund.identity.internal.entity.SystemRole.class, SystemRoles.CLAN_HEAD)))
                .phoneNumber("0999070001")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_70_MEMBER").memberId(donor.getMemberId()).phoneNumber("0999070002")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());

        eventRepository.save(Event.builder()
                .eventId(EVENT).clanId(CLAN).eventName("Giỗ Tổ 2026")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Từ đường").status(EventStatus.Ongoing)
                .createdBy(HEAD_ACCOUNT).build());

        eventRepository.save(Event.builder()
                .eventId("EVT_70_FOREIGN").clanId(OTHER_CLAN).eventName("Sự kiện khác")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Nơi khác").status(EventStatus.Ongoing)
                .createdBy(HEAD_ACCOUNT).build());

        insertTask("TSK_70_1", "Mua hương nến");
        insertTask("TSK_70_2", "Thuê mâm cỗ");
        insertTask("TSK_70_3", "Thuê loa đài");

        // ADV_1: settled by a Valid settlement; ADV_2: past deadline, no settlement (Overdue);
        // ADV_3: open, deadline in the future (PendingSettlement).
        insertAdvance("ADV_70_1", "TSK_70_1", "2000000.00", "2026-03-01T02:00:00Z", "2026-03-10T02:00:00Z", "ChoGiaoTien");
        insertAdvance("ADV_70_2", "TSK_70_2", "1000000.00", "2026-03-02T02:00:00Z", "2026-03-05T02:00:00Z", "ChuaTatToan");
        insertAdvance("ADV_70_3", "TSK_70_3", "500000.00", "2026-03-03T02:00:00Z", Instant.now().plus(30, java.time.temporal.ChronoUnit.DAYS).toString(), "ChuaTatToan");
        // ADV_4: past deadline and NO settlement at all -> Overdue
        entityManager.createNativeQuery("""
                        INSERT INTO event_tasks (task_id, event_id, task_name, deadline, status, created_by)
                        VALUES ('TSK_70_4', :event, 'Trang trí', '2026-03-14T02:00:00Z', 'Unassigned', :account)
                        """)
                .setParameter("event", EVENT).setParameter("account", HEAD_ACCOUNT).executeUpdate();
        insertAdvance("ADV_70_4", "TSK_70_4", "300000.00", "2026-03-04T02:00:00Z", "2026-03-05T02:00:00Z", "ChuaTatToan");
        entityManager.flush();
        entityManager.clear();
        insertSettlement("STL_70_1", "ADV_70_1", "1800000.00", "-200000.00", "Valid",
                "2026-03-11T02:00:00Z", "Hoá đơn chợ");
        insertSettlement("STL_70_2", "ADV_70_2", "600000.00", "-400000.00", "PendingReview",
                null, "Chờ giải trình");

        insertContribution("CTB_70_CASH", "Cash", null, "3000000.00", "PT-70-001", "2026-03-04T02:00:00Z");
        insertContribution("CTB_70_KIND", "InKind", "Pending", "1500000.00", "PT-70-002", "2026-03-05T02:00:00Z");
        insertContribution("CTB_70_RETURNED", "InKind", "Returned", "500000.00", "PT-70-003", "2026-03-06T02:00:00Z");
    }

    private void insertTask(String taskId, String name) {
        eventTaskRepository.save(com.familyfund.event.internal.entity.EventTask.builder()
                .taskId(taskId).eventId(EVENT).taskName(name)
                .deadline(Instant.parse("2026-03-14T02:00:00Z"))
                .status(com.familyfund.event.api.dto.TaskStatus.Unassigned)
                .createdBy(HEAD_ACCOUNT).build());
    }

    private void insertAdvance(String advanceId, String taskId, String amount, String receivedDate,
                               String deadline, String status) {
        entityManager.createNativeQuery("""
                        INSERT INTO advance_vouchers (advance_voucher_id, task_id, recipient_member_id, advance_amount,
                                                      received_date, settlement_deadline, created_by_account_id, status,
                                                      clan_id, created_at, updated_at)
                        VALUES (:id, :taskId, :recipient, :amount, :received, :deadline, :account, :status, :clan,
                                CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                        """)
                .setParameter("id", advanceId)
                .setParameter("taskId", taskId)
                .setParameter("recipient", RECIPIENT)
                .setParameter("amount", new BigDecimal(amount))
                .setParameter("received", java.sql.Timestamp.from(Instant.parse(receivedDate)))
                .setParameter("deadline", java.sql.Timestamp.from(Instant.parse(deadline)))
                .setParameter("account", HEAD_ACCOUNT)
                .setParameter("status", status)
                .setParameter("clan", CLAN)
                .executeUpdate();
    }

    private void insertSettlement(String settlementId, String advanceId, String actual, String difference,
                                  String status, String settledAt, String notes) {
        entityManager.createNativeQuery("""
                        INSERT INTO expense_settlement_vouchers (settlement_voucher_id, advance_voucher_id,
                                                                 actual_expense_amount, difference_amount,
                                                                 treasurer_account_id, status, settled_at,
                                                                 expense_notes, clan_id, created_at)
                        VALUES (:id, :advanceId, :actual, :difference, :treasurer, :status, :settledAt, :notes,
                                :clan, CURRENT_TIMESTAMP)
                        """)
                .setParameter("id", settlementId)
                .setParameter("advanceId", advanceId)
                .setParameter("actual", new BigDecimal(actual))
                .setParameter("difference", new BigDecimal(difference))
                .setParameter("treasurer", HEAD_ACCOUNT)
                .setParameter("status", status)
                .setParameter("settledAt", settledAt != null ? java.sql.Timestamp.from(Instant.parse(settledAt)) : null)
                .setParameter("notes", notes)
                .setParameter("clan", CLAN)
                .executeUpdate();
    }

    private void insertContribution(String contributionId, String type, String inKindStatus, String amount,
                                    String receiptNumber, String date) {
        entityManager.createNativeQuery("""
                        INSERT INTO contributions (contribution_id, event_id, payer_member_id, receiver_account_id,
                                                   contribution_date, contribution_type, total_monetary_value)
                        VALUES (:id, :event, :payer, :receiver, :date, :type, :amount)
                        """)
                .setParameter("id", contributionId)
                .setParameter("event", EVENT)
                .setParameter("payer", DONOR)
                .setParameter("receiver", HEAD_ACCOUNT)
                .setParameter("date", java.sql.Timestamp.from(Instant.parse(date)))
                .setParameter("type", type)
                .setParameter("amount", new BigDecimal(amount))
                .executeUpdate();

        if ("Cash".equals(type)) {
            entityManager.createNativeQuery("""
                            INSERT INTO cash_contributions (contribution_id, amount, payment_method, receipt_number)
                            VALUES (:id, :amount, 'Cash', :receipt)
                            """)
                    .setParameter("id", contributionId)
                    .setParameter("amount", new BigDecimal(amount))
                    .setParameter("receipt", receiptNumber)
                    .executeUpdate();
        } else {
            entityManager.createNativeQuery("""
                            INSERT INTO in_kind_contributions (contribution_id, item_name, quantity, unit,
                                                               estimated_value, converted_monetary_value,
                                                               conversion_method, processing_status, receipt_number)
                            VALUES (:id, 'Mâm cỗ mặn', 1, 'mâm', :amount, :amount, 'BtcBenchmark', :status, :receipt)
                            """)
                    .setParameter("id", contributionId)
                    .setParameter("amount", new BigDecimal(amount))
                    .setParameter("status", inKindStatus)
                    .setParameter("receipt", receiptNumber)
                    .executeUpdate();
        }
        entityManager.flush();
        entityManager.clear();
    }

    @org.junit.jupiter.api.AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    private org.springframework.security.core.Authentication auth(String accountId, String memberId, String... roles) {
        List<org.springframework.security.core.GrantedAuthority> authorities = java.util.Arrays.stream(roles)
                .map(role -> (org.springframework.security.core.GrantedAuthority)
                        new org.springframework.security.core.authority.SimpleGrantedAuthority(role))
                .toList();
        return new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new com.familyfund.core.security.MemberLinkedPrincipal() {
                    @Override
                    public String getAccountId() {
                        return accountId;
                    }

                    @Override
                    public String getMemberId() {
                        return memberId;
                    }
                }, "n/a", authorities);
    }

    // ------------------------------------------------------------------ ledger

    @Test
    @DisplayName("200: lists advances, contribution receipts and settlements of the event")
    void listsAllVoucherTypes() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.event.eventId").value(EVENT))
                .andExpect(jsonPath("$.data.summary.advanceCount").value(4))
                .andExpect(jsonPath("$.data.summary.contributionCount").value(3))
                .andExpect(jsonPath("$.data.summary.settlementCount").value(2))
                .andExpect(jsonPath("$.data.summary.voucherCount").value(9))
                .andExpect(jsonPath("$.data.vouchers.length()").value(9))
                .andExpect(jsonPath("$.data.summary.byType.length()").value(3));
    }

    @Test
    @DisplayName("the derived settlement state of an advance: settled, overdue or still open")
    void derivesAdvanceStates() throws Exception {
        String body = mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .param("voucherType", "Advance")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.vouchers.length()").value(4))
                .andReturn().getResponse().getContentAsString();

        /// the settled advance takes its settlement's status, the open one is PendingSettlement, the overdue one Overdue
        assertThat(body).contains("ADV_70_1").contains("\"status\":\"Valid\"");
        assertThat(body).contains("ADV_70_3").contains("\"status\":\"PendingSettlement\"");
        assertThat(body).contains("ADV_70_4").contains("\"status\":\"Overdue\"");
        assertThat(body).doesNotContain("\"status\":\"PendingSettlement\",\"settled\":true");
    }

    @Test
    @DisplayName("a returned in-kind offering is still listed but not counted as income")
    void listsReturnedInKindWithoutCountingIt() throws Exception {
        String body = mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.cashIncome").value(3000000.00))
                .andExpect(jsonPath("$.data.summary.inKindIncome").value(1500000.00))
                .andExpect(jsonPath("$.data.summary.totalIncome").value(4500000.00))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("CTB_70_RETURNED").contains("Returned");
    }

    // ------------------------------------------------------------------ balance

    @Test
    @DisplayName("200: the revenue-expense balance matches the US-14 transparency report of the same event")
    void balanceMatchesTransparencyReport() throws Exception {
        TenantContext.setClanId(CLAN);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new com.familyfund.core.security.JwtPrincipal(HEAD_ACCOUNT, RECIPIENT, CLAN), null,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(SystemRoles.CLAN_HEAD))));
        EventTransparencyReportResponse transparency;
        try { transparency = eventService.getTransparencyReport(EVENT); }
        finally { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }

        mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.totalIncome").value(transparency.totalRevenueValue().doubleValue()))
                .andExpect(jsonPath("$.data.summary.totalExpense").value(transparency.totalActualExpense().doubleValue()))
                .andExpect(jsonPath("$.data.summary.pendingExpense").value(transparency.pendingExpenseAmount().doubleValue()))
                .andExpect(jsonPath("$.data.summary.balanceStatus").value(transparency.totalBalanceStatus()))
                .andExpect(jsonPath("$.data.summary.totalExpense").value(1800000.00))
                .andExpect(jsonPath("$.data.summary.pendingExpense").value(600000.00))
                .andExpect(jsonPath("$.data.summary.balance").value(2700000.00));
    }

    // ------------------------------------------------------------------ filters and guard rails

    @Test
    @DisplayName("voucherType narrows the list without changing the balance")
    void filtersByVoucherType() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .param("voucherType", "Contribution")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.vouchers.length()").value(3))
                .andExpect(jsonPath("$.data.filters.voucherType").value("Contribution"))
                .andExpect(jsonPath("$.data.summary.voucherCount").value(9))
                .andExpect(jsonPath("$.data.summary.balance").value(2700000.00));
    }

    @Test
    @DisplayName("paging slices the ledger but keeps the totals of the whole set")
    void paginates() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .param("size", "3")
                        .param("page", "1")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.vouchers.length()").value(3))
                .andExpect(jsonPath("$.data.page.page").value(1))
                .andExpect(jsonPath("$.data.page.totalElements").value(9))
                .andExpect(jsonPath("$.data.page.totalPages").value(3));
    }

    @Test
    @DisplayName("400: eventId is mandatory, 404: an event of another clan")
    void validatesEvent() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get(PATH)
                        .param("eventId", "EVT_70_FOREIGN")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("403: a plain member, 401: anonymous")
    void guardsAccess() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_70_MEMBER", DONOR, SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get(PATH).param("eventId", EVENT).header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export: real xlsx and pdf files over HTTP")
    void exportsLedger() throws Exception {
        byte[] xlsx = mockMvc.perform(get(PATH + "/export")
                        .param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(xlsx, 0, 2, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("PK");

        byte[] pdf = mockMvc.perform(get(PATH + "/export")
                        .param("eventId", EVENT)
                        .param("format", "pdf")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF");
    }

    @Test
    @DisplayName("US-70 RBAC matrix across Global Roles and Contextual Event Roles (Ongoing + Closed)")
    void rbacMatrixAcrossGlobalAndContextualRoles() throws Exception {
        // Seed second branch + child branch for subtree verification and Closed event
        FamilyBranch chi2 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_70_CHI2").clanId(CLAN).branchName("Chi 2").generationLevel(2).build());
        FamilyBranch chi2Sub = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_70_CHI2_SUB").clanId(CLAN).branchName("Phân Chi 2.1")
                .parentBranch(chi2).generationLevel(3).build());

        Member branchHead = memberRepository.save(Member.builder()
                .memberId("MEM_70_BH").fullName("Trưởng Chi 2").gender("Male").generation(2).branch(chi2).build());
        chi2.setRepresentative(branchHead);
        branchRepository.saveAndFlush(chi2);

        Member subMember = memberRepository.save(Member.builder()
                .memberId("MEM_70_SUB").fullName("Con Cháu Chi 2.1").gender("Female").generation(3).branch(chi2Sub).build());
        Member treasurerMember = memberRepository.save(Member.builder()
                .memberId("MEM_70_TR").fullName("Thủ Quỹ Sự Kiện").gender("Female").generation(2).branch(chi2).build());
        Member organizerHead = memberRepository.save(Member.builder()
                .memberId("MEM_70_HO").fullName("Trưởng BTC").gender("Male").generation(2).branch(chi2).build());

        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_70_BH").memberId(branchHead.getMemberId()).phoneNumber("0999070010")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_70_TR").memberId(treasurerMember.getMemberId()).phoneNumber("0999070011")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_70_HO").memberId(organizerHead.getMemberId()).phoneNumber("0999070012")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());

        // Assign EventTreasurer & HeadOfOrganizer on EVT_70_IT (Ongoing)
        entityManager.createNativeQuery("""
                INSERT INTO event_personnel (event_id, member_id, event_role, is_read_only, assigned_date)
                VALUES (:evt, :tr, 'EventTreasurer', false, CURRENT_TIMESTAMP),
                       (:evt, :ho, 'HeadOfOrganizer', false, CURRENT_TIMESTAMP)
                """)
                .setParameter("evt", EVENT)
                .setParameter("tr", treasurerMember.getMemberId())
                .setParameter("ho", organizerHead.getMemberId())
                .executeUpdate();

        // Add cash contribution from subMember (inside BR_70_CHI2_SUB) on EVENT
        entityManager.createNativeQuery("""
                INSERT INTO contributions (contribution_id, event_id, payer_member_id, receiver_account_id,
                                           contribution_date, contribution_type, total_monetary_value)
                VALUES ('CTB_70_SUB', :evt, :sub, :receiver, :date, 'Cash', 750000.00)
                """)
                .setParameter("evt", EVENT)
                .setParameter("sub", subMember.getMemberId())
                .setParameter("receiver", HEAD_ACCOUNT)
                .setParameter("date", java.sql.Timestamp.from(Instant.parse("2026-03-07T02:00:00Z")))
                .executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO cash_contributions (contribution_id, amount, payment_method, receipt_number)
                VALUES ('CTB_70_SUB', 750000.00, 'Cash', 'PT-SUB-01')
                """)
                .executeUpdate();

        // Seed second event in same clan where ACC_70_TR / ACC_70_HO have NO role -> must get 403
        eventRepository.save(Event.builder()
                .eventId("EVT_70_OTHER_OWN").clanId(CLAN).eventName("Sự kiện khác trong họ")
                .eventDatetime(Instant.parse("2026-04-01T01:00:00Z"))
                .location("Từ đường").status(EventStatus.Ongoing)
                .createdBy(HEAD_ACCOUNT).build());

        // Seed Closed event where EventTreasurer & HeadOfOrganizer keep read access
        eventRepository.save(Event.builder()
                .eventId("EVT_70_CLOSED").clanId(CLAN).eventName("Giỗ Tổ Đã Đóng")
                .eventDatetime(Instant.parse("2026-02-01T01:00:00Z"))
                .location("Từ đường").status(EventStatus.Closed)
                .createdBy(HEAD_ACCOUNT).build());
        entityManager.createNativeQuery("""
                INSERT INTO event_personnel (event_id, member_id, event_role, is_read_only, assigned_date)
                VALUES ('EVT_70_CLOSED', :tr, 'EventTreasurer', true, CURRENT_TIMESTAMP),
                       ('EVT_70_CLOSED', :ho, 'HeadOfOrganizer', true, CURRENT_TIMESTAMP)
                """)
                .setParameter("tr", treasurerMember.getMemberId())
                .setParameter("ho", organizerHead.getMemberId())
                .executeUpdate();
        entityManager.flush();

        // 1. ROLE_ADMIN -> 200 OK (JSON + export)
        mockMvc.perform(get(PATH).param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_70_ADMIN", null, SystemRoles.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page.totalElements").value(10));

        // 2. EventTreasurer & HeadOfOrganizer on Ongoing + Closed events -> 200 OK (JSON + export)
        for (var actor : List.of(
                auth("ACC_70_TR", treasurerMember.getMemberId(), SystemRoles.MEMBER),
                auth("ACC_70_HO", organizerHead.getMemberId(), SystemRoles.MEMBER))) {
            mockMvc.perform(get(PATH).param("eventId", EVENT)
                            .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                            .with(authentication(actor)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.page.totalElements").value(10));

            mockMvc.perform(get(PATH + "/export").param("eventId", EVENT)
                            .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                            .with(authentication(actor)))
                    .andExpect(status().isOk());

            mockMvc.perform(get(PATH).param("eventId", "EVT_70_CLOSED")
                            .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                            .with(authentication(actor)))
                    .andExpect(status().isOk());

            mockMvc.perform(get(PATH + "/export").param("eventId", "EVT_70_CLOSED")
                            .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                            .with(authentication(actor)))
                    .andExpect(status().isOk());

            mockMvc.perform(get(PATH).param("eventId", "EVT_70_OTHER_OWN")
                            .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                            .with(authentication(actor)))
                    .andExpect(status().isForbidden());
        }

        // 3. ROLE_BRANCH_HEAD -> 200 OK, strictly scoped to managed subtree (only CTB_70_SUB)
        mockMvc.perform(get(PATH).param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_70_BH", branchHead.getMemberId(),
                                SystemRoles.BRANCH_HEAD, SystemRoles.MEMBER))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.vouchers.length()").value(1))
                .andExpect(jsonPath("$.data.vouchers[0].voucherId").value("CTB_70_SUB"))
                .andExpect(jsonPath("$.data.summary.cashIncome").value(750000.0));

        // 4. Plain ROLE_MEMBER -> 403 Forbidden on both JSON & export
        mockMvc.perform(get(PATH + "/export").param("eventId", EVENT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_70_MEMBER", DONOR, SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());
    }
}