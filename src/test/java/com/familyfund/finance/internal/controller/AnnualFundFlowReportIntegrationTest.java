package com.familyfund.finance.internal.controller;

import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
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
 * Integration tests of {@code GET /api/v1/reports/annual-fund-flow} (US-71) over the real stack: the per-year and per-month
 * aggregation of {@code immutable_ledgers}, the opening/closing balance chain, and the "matches the ledger" invariant.
 *
 * <p>Ledger rows are inserted with native SQL in chronological order: the V34 trigger fills {@code previous_hash} and
 * {@code record_hash} and rejects backdated inserts, which is exactly the production behaviour we want the report to read.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class AnnualFundFlowReportIntegrationTest {

    private static final String CLAN = "CLAN_71_IT";
    private static final String PATH = "/api/v1/reports/annual-fund-flow";
    private static final String HEAD_ACCOUNT = "ACC_71_HEAD";
    private static final String MEMBER_ACCOUNT = "ACC_71_MEMBER";
    private static final String MEMBER_ID = "MEM_71_MEMBER";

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
    private EntityManager entityManager;

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        clanRepository.save(Clan.builder().clanId(CLAN).clanName("Dòng họ US-71").build());

        FamilyBranch branch = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_71").clanId(CLAN).branchName("Chi Trưởng").generationLevel(1).build());
        Member member = memberRepository.save(Member.builder()
                .memberId(MEMBER_ID).fullName("Lê Văn Thành").gender("Male").generation(2).branch(branch).build());
        branch.setRepresentative(member);
        branchRepository.saveAndFlush(branch);

        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(HEAD_ACCOUNT).phoneNumber("0999071001")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(MEMBER_ACCOUNT).memberId(MEMBER_ID).phoneNumber("0999071002")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());

        eventRepository.save(Event.builder()
                .eventId("EVT_71_A").clanId(CLAN).eventName("Giỗ Tổ 2025")
                .eventDatetime(Instant.parse("2025-03-15T01:00:00Z")).location("Từ đường")
                .status(EventStatus.Closed).createdBy(HEAD_ACCOUNT).build());
        eventRepository.save(Event.builder()
                .eventId("EVT_71_B").clanId(CLAN).eventName("Giỗ Tổ 2026")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z")).location("Từ đường")
                .status(EventStatus.Ended).createdBy(HEAD_ACCOUNT).build());

        // chronological order is mandatory: the V34 trigger rejects backdated inserts per clan
        insertLedger("LDG_71_1", "SurplusTransfer", "EVT_71_A", "5000000.00", "5000000.00", "2025-06-15T02:00:00Z",
                "Kết chuyển thặng dư sự kiện Giỗ Tổ 2025");
        insertLedger("LDG_71_2", "CommonFundDisbursement", null, "-2000000.00", "3000000.00", "2025-12-20T02:00:00Z",
                "Chi mua sắm bàn thờ chung");
        insertLedger("LDG_71_3", "OpeningBalanceCarryForward", null, "0.00", "3000000.00", "2026-01-02T02:00:00Z",
                "Khóa sổ dư đầu kỳ 2026");
        insertLedger("LDG_71_4", "SurplusTransfer", "EVT_71_B", "4000000.00", "7000000.00", "2026-03-10T02:00:00Z",
                "Kết chuyển thặng dư sự kiện Giỗ Tổ 2026");
        insertLedger("LDG_71_5", "CommonFundDisbursement", null, "-1500000.00", "5500000.00", "2026-07-05T02:00:00Z",
                "Chi sửa mái từ đường");
        insertLedger("LDG_71_6", "AdjustmentTransaction", null, "-500000.00", "5000000.00", "2026-09-12T02:00:00Z",
                "Bù trừ sai sót ghi sổ");

        // US-71 (#287): sealing 2025 in early 2026 must mark audit_year 2025 (not 2026) as sealed.
        entityManager.createNativeQuery("""
                        INSERT INTO ledger_annual_audits (
                            audit_id, clan_id, audit_year, next_period_year, audit_date,
                            system_balance, actual_balance, discrepancy_amount, audit_status,
                            closing_transaction_id, opening_balance_next_period, auditor_account_id, created_at
                        ) VALUES (
                            'AUD_71_2025', :clan, 2025, 2026, :auditDate,
                            3000000.00, 3000000.00, 0.00, 'Matched',
                            'LDG_71_3', 3000000.00, :auditor, :auditDate
                        )
                        """)
                .setParameter("clan", CLAN)
                .setParameter("auditDate", java.sql.Timestamp.from(Instant.parse("2026-01-02T02:00:00Z")))
                .setParameter("auditor", HEAD_ACCOUNT)
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
    }

    private void insertLedger(String transactionId, String type, String eventId, String amount, String runningBalance,
                              String createdAt, String description) {
        entityManager.createNativeQuery("""
                        INSERT INTO immutable_ledgers (transaction_id, clan_id, event_id, transaction_type, amount,
                                                       running_balance, description, created_by_account_id,
                                                       approved_by_account_id, created_at)
                        VALUES (:id, :clan, :event, :type, :amount, :balance, :description, :creator, :approver, :createdAt)
                        """)
                .setParameter("id", transactionId)
                .setParameter("clan", CLAN)
                .setParameter("event", eventId)
                .setParameter("type", type)
                .setParameter("amount", new BigDecimal(amount))
                .setParameter("balance", new BigDecimal(runningBalance))
                .setParameter("description", description)
                .setParameter("creator", HEAD_ACCOUNT)
                .setParameter("approver", HEAD_ACCOUNT)
                .setParameter("createdAt", java.sql.Timestamp.from(Instant.parse(createdAt)))
                .executeUpdate();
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

    // ------------------------------------------------------------------ balance sheet

    @Test
    @DisplayName("200: one row per fiscal year with income, big-ticket spending, carried surplus and closing balance")
    void returnsYearlyBalanceSheet() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.yearCount").value(2))
                .andExpect(jsonPath("$.data.summary.totalIncome").value(9000000.00))
                .andExpect(jsonPath("$.data.summary.totalExpense").value(4000000.00))
                .andExpect(jsonPath("$.data.summary.eventSurplusTotal").value(9000000.00))
                .andExpect(jsonPath("$.data.summary.commonFundExpense").value(3500000.00))
                .andExpect(jsonPath("$.data.summary.closingBalance").value(5000000.00))
                .andExpect(jsonPath("$.data.summary.consistent").value(true))
                .andExpect(jsonPath("$.data.years[0].year").value(2025))
                .andExpect(jsonPath("$.data.years[0].openingBalance").value(0.00))
                .andExpect(jsonPath("$.data.years[0].eventSurplusTotal").value(5000000.00))
                .andExpect(jsonPath("$.data.years[0].commonFundExpense").value(2000000.00))
                .andExpect(jsonPath("$.data.years[0].closingBalance").value(3000000.00))
                .andExpect(jsonPath("$.data.years[0].sealed").value(true))
                .andExpect(jsonPath("$.data.years[1].year").value(2026))
                .andExpect(jsonPath("$.data.years[1].openingBalance").value(3000000.00))
                .andExpect(jsonPath("$.data.years[1].eventSurplusTotal").value(4000000.00))
                .andExpect(jsonPath("$.data.years[1].commonFundExpense").value(1500000.00))
                .andExpect(jsonPath("$.data.years[1].adjustmentTotal").value(-500000.00))
                .andExpect(jsonPath("$.data.years[1].closingBalance").value(5000000.00))
                .andExpect(jsonPath("$.data.years[1].sealed").value(false))
                .andExpect(jsonPath("$.data.years[1].eventCount").value(1));
    }

    @Test
    @DisplayName("the closing balance of each year equals the running balance sealed in the ledger")
    void matchesLedgerRunningBalance() throws Exception {
        BigDecimal ledgerBalance = (BigDecimal) entityManager.createNativeQuery(
                        "SELECT running_balance FROM immutable_ledgers WHERE clan_id = :clan "
                                + "ORDER BY created_at DESC, transaction_id DESC LIMIT 1")
                .setParameter("clan", CLAN)
                .getSingleResult();

        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.closingBalance").value(ledgerBalance.doubleValue()))
                .andExpect(jsonPath("$.data.years[1].closingBalance").value(ledgerBalance.doubleValue()));
    }

    @Test
    @DisplayName("the monthly series feeds the balance chart and ends on the current balance")
    void returnsBalanceTrend() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.balanceTrend.length()").value(6))
                .andExpect(jsonPath("$.data.balanceTrend[0].period").value("2025-06"))
                .andExpect(jsonPath("$.data.balanceTrend[0].closingBalance").value(5000000.00))
                .andExpect(jsonPath("$.data.balanceTrend[5].period").value("2026-09"))
                .andExpect(jsonPath("$.data.balanceTrend[5].closingBalance").value(5000000.00))
                .andExpect(jsonPath("$.data.balanceTrend[5].expense").value(500000.00));
    }

    // ------------------------------------------------------------------ filters and guard rails

    @Test
    @DisplayName("fromYear keeps the real opening balance of the selected year")
    void filtersByYearRange() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("fromYear", "2026")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.years.length()").value(1))
                .andExpect(jsonPath("$.data.years[0].openingBalance").value(3000000.00))
                .andExpect(jsonPath("$.data.summary.openingBalance").value(3000000.00))
                .andExpect(jsonPath("$.data.summary.totalIncome").value(4000000.00))
                .andExpect(jsonPath("$.data.balanceTrend.length()").value(4));
    }

    @Test
    @DisplayName("400: an inverted year range, 400: a malformed year")
    void validatesYears() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("fromYear", "2026")
                        .param("toYear", "2025")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get(PATH)
                        .param("fromYear", "abc")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("403: branch heads and members do not see the clan-wide fund ledger; 401 anonymous")
    void guardsAccess() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(MEMBER_ACCOUNT, MEMBER_ID, SystemRoles.BRANCH_HEAD))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(MEMBER_ACCOUNT, MEMBER_ID, SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get(PATH).header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export: real xlsx and pdf files over HTTP")
    void exportsReport() throws Exception {
        byte[] xlsx = mockMvc.perform(get(PATH + "/export")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(xlsx, 0, 2, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("PK");

        byte[] pdf = mockMvc.perform(get(PATH + "/export")
                        .param("format", "pdf")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF");
    }
}