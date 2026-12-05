package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.api.dto.ConversionMethod;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.entity.CashContribution;
import com.familyfund.contribution.internal.entity.Contribution;
import com.familyfund.contribution.internal.entity.ContributionMemberDetail;
import com.familyfund.contribution.internal.entity.InKindContribution;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.contribution.internal.repository.ContributionMemberDetailRepository;
import com.familyfund.contribution.internal.repository.ContributionRepository;
import com.familyfund.contribution.internal.repository.InKindContributionRepository;
import com.familyfund.contribution.internal.service.BranchContributionService;
import com.familyfund.core.security.MemberLinkedPrincipal;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests of {@code GET /api/v1/reports/branch-contributions} (US-69) over the real stack: the recursive
 * aggregation SQL, the branch tree from {@code genealogy::api}, Spring Security and {@code TenantFilter} against the
 * Flyway schema in PostgreSQL.
 *
 * <p>The tree is three levels deep (BR_T1 → BR_T2 → BR_T3) plus a sibling root (BR_T4), so a roll-up bug that only
 * adds one level of children fails here. One test pins the report against
 * {@link BranchContributionService#tinhTongDongGopDeQuy} — the two endpoints must agree on the same clan.</p>
 *
 * <p>Every test runs inside a transaction that is rolled back, so the shared database keeps no rows.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class BranchContributionsReportIntegrationTest {

    private static final String CLAN = "CLAN_69_IT";
    private static final String OTHER_CLAN = "CLAN_69_OTHER";
    private static final String PATH = "/api/v1/reports/branch-contributions";
    private static final String HEAD_ACCOUNT = "ACC_69_HEAD";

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
    private ContributionRepository contributionRepository;
    @Autowired
    private CashContributionRepository cashContributionRepository;
    @Autowired
    private InKindContributionRepository inKindContributionRepository;
    @Autowired
    private ContributionMemberDetailRepository contributionMemberDetailRepository;
    @Autowired
    private BranchContributionService branchContributionService;
    @Autowired
    private EntityManager entityManager;

    private String eventId;
    private String secondEventId;

    private record Principal(String getAccountId, String getMemberId) implements MemberLinkedPrincipal {}

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        clanRepository.save(Clan.builder().clanId(CLAN).clanName("Dòng họ US-69").build());
        clanRepository.save(Clan.builder().clanId(OTHER_CLAN).clanName("Dòng họ Khác US-69").build());

        // BR_T1 ── BR_T2 ── BR_T3
        //      └── (BR_T4 is a separate root)
        FamilyBranch t1 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_T1").clanId(CLAN).branchName("Chi Trưởng").generationLevel(1).build());
        FamilyBranch t2 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_T2").clanId(CLAN).branchName("Chi Hai").generationLevel(2).parentBranch(t1).build());
        FamilyBranch t3 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_T3").clanId(CLAN).branchName("Chi Hai - Nhánh 1").generationLevel(3).parentBranch(t2).build());
        FamilyBranch t4 = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_T4").clanId(CLAN).branchName("Chi Ba").generationLevel(2).build());

        Member m1 = memberRepository.save(Member.builder()
                .memberId("MEM_T1").fullName("Nguyễn Văn Trưởng").gender("Male").generation(2).branch(t1).build());
        Member m2 = memberRepository.save(Member.builder()
                .memberId("MEM_T2").fullName("Nguyễn Văn Hai").gender("Male").generation(3).branch(t2).build());
        Member m3 = memberRepository.save(Member.builder()
                .memberId("MEM_T3").fullName("Nguyễn Văn Ba").gender("Male").generation(4).branch(t3).build());
        Member m4 = memberRepository.save(Member.builder()
                .memberId("MEM_T4").fullName("Nguyễn Văn Tư").gender("Male").generation(3).branch(t4).build());

        t1.setRepresentative(m1);
        branchRepository.saveAndFlush(t1);
        t2.setRepresentative(m2);
        branchRepository.saveAndFlush(t2);

        // events.created_by and contributions.receiver_account_id are FKs to user_accounts.
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(HEAD_ACCOUNT).phoneNumber("0999006901")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_69_BRANCH").memberId(m2.getMemberId()).phoneNumber("0999006902")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_69_MEMBER").memberId(m1.getMemberId()).phoneNumber("0999006903")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());

        eventId = "EVT_69_IT";
        eventRepository.save(Event.builder()
                .eventId(eventId).clanId(CLAN).eventName("Giỗ Tổ 2026")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Từ đường").status(EventStatus.Ongoing)
                .createdBy(HEAD_ACCOUNT).build());

        secondEventId = "EVT_69_IT_2";
        eventRepository.save(Event.builder()
                .eventId(secondEventId).clanId(CLAN).eventName("Đám giỗ Chi Ba")
                .eventDatetime(Instant.parse("2026-04-15T01:00:00Z"))
                .location("Từ đường").status(EventStatus.Ongoing)
                .createdBy(HEAD_ACCOUNT).build());

        cashContribution("CTB_69_C1", eventId, m1.getMemberId(), "1000000.00", "2026-03-01T02:00:00Z");
        cashContribution("CTB_69_C2", eventId, m2.getMemberId(), "2000000.00", "2026-03-02T02:00:00Z");
        inKindContribution("CTB_69_C3", eventId, m3.getMemberId(), "3000000.00", "2026-03-03T02:00:00Z");
        cashContribution("CTB_69_C4", secondEventId, m4.getMemberId(), "700000.00", "2026-04-02T02:00:00Z");
        // 2025 contribution: only the year filter can see it
        cashContribution("CTB_69_C5", eventId, m4.getMemberId(), "500000.00", "2025-12-31T02:00:00Z");

        // A contribution of ANOTHER clan must never appear in the report
        eventRepository.save(Event.builder()
                .eventId("EVT_69_FOREIGN").clanId(OTHER_CLAN).eventName("Sự kiện dòng họ khác")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Nơi khác").status(EventStatus.Ongoing)
                .createdBy(HEAD_ACCOUNT).build());
        contributionRepository.saveAndFlush(Contribution.builder()
                .contributionId("CTB_69_FOREIGN").eventId("EVT_69_FOREIGN")
                .payerMemberId(m1.getMemberId()).receiverAccountId(HEAD_ACCOUNT)
                .contributionDate(Instant.parse("2026-03-05T02:00:00Z"))
                .contributionType(ContributionType.Cash)
                .totalMonetaryValue(new BigDecimal("99000000.00")).build());
        contributionMemberDetailRepository.saveAndFlush(ContributionMemberDetail.builder()
                .contributionId("CTB_69_FOREIGN").memberId(m1.getMemberId())
                .recordedAmount(new BigDecimal("99000000.00")).build());

        // contribution_date is owned by @CreationTimestamp, so the seeded dates must be stamped in SQL.
        stampDate("CTB_69_C1", "2026-03-01T02:00:00Z");
        stampDate("CTB_69_C2", "2026-03-02T02:00:00Z");
        stampDate("CTB_69_C3", "2026-03-03T02:00:00Z");
        stampDate("CTB_69_C4", "2026-04-02T02:00:00Z");
        stampDate("CTB_69_C5", "2025-12-31T02:00:00Z");
        stampDate("CTB_69_FOREIGN", "2026-03-05T02:00:00Z");
    }

    private void cashContribution(String id, String event, String memberId, String amount, String date) {
        contributionRepository.saveAndFlush(Contribution.builder()
                .contributionId(id).eventId(event).payerMemberId(memberId).receiverAccountId(HEAD_ACCOUNT)
                .contributionDate(Instant.parse(date)).contributionType(ContributionType.Cash)
                .totalMonetaryValue(new BigDecimal(amount)).build());
        cashContributionRepository.saveAndFlush(CashContribution.builder()
                .contributionId(id).amount(new BigDecimal(amount))
                .paymentMethod(PaymentMethod.Cash).receiptNumber("PT-" + id).build());
        contributionMemberDetailRepository.saveAndFlush(ContributionMemberDetail.builder()
                .contributionId(id).memberId(memberId).recordedAmount(new BigDecimal(amount)).build());
    }

    private void inKindContribution(String id, String event, String memberId, String amount, String date) {
        contributionRepository.saveAndFlush(Contribution.builder()
                .contributionId(id).eventId(event).payerMemberId(memberId).receiverAccountId(HEAD_ACCOUNT)
                .contributionDate(Instant.parse(date)).contributionType(ContributionType.InKind)
                .totalMonetaryValue(new BigDecimal(amount)).build());
        inKindContributionRepository.saveAndFlush(InKindContribution.builder()
                .contributionId(id).itemName("Mâm cỗ mặn").quantity(new BigDecimal("1.00")).unit("mâm")
                .estimatedValue(new BigDecimal(amount)).convertedMonetaryValue(new BigDecimal(amount))
                .conversionMethod(ConversionMethod.BtcBenchmark)
                .processingStatus(InKindProcessingStatus.Consumed)
                .receiptNumber("PT-" + id).build());
        contributionMemberDetailRepository.saveAndFlush(ContributionMemberDetail.builder()
                .contributionId(id).memberId(memberId).recordedAmount(new BigDecimal(amount)).build());
    }

    private void stampDate(String contributionId, String instant) {
        entityManager.flush();
        entityManager.createNativeQuery(
                        "UPDATE contributions SET contribution_date = :when WHERE contribution_id = :id")
                .setParameter("when", java.sql.Timestamp.from(Instant.parse(instant)))
                .setParameter("id", contributionId)
                .executeUpdate();
        entityManager.clear();
    }

    @org.junit.jupiter.api.AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    private org.springframework.security.core.Authentication auth(String accountId, String memberId, String... roles) {
        List<org.springframework.security.core.GrantedAuthority> authorities = Arrays.stream(roles)
                .map(role -> (org.springframework.security.core.GrantedAuthority)
                        new org.springframework.security.core.authority.SimpleGrantedAuthority(role))
                .toList();
        return new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new Principal(accountId, memberId), "n/a", authorities);
    }

    // ------------------------------------------------------------------ roll-up

    @Test
    @DisplayName("200: every branch reports direct + rolled-up totals over the whole clan")
    void rollsUpTheClanTree() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.branchCount").value(4))
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(7200000.00))
                // BR_T1 = 1,000,000 own + 2,000,000 (BR_T2) + 3,000,000 (BR_T3)
                .andExpect(jsonPath("$.data.branches[0].branchId").value("BR_T1"))
                .andExpect(jsonPath("$.data.branches[0].directTotalAmount").value(1000000.00))
                .andExpect(jsonPath("$.data.branches[0].descendantsTotalAmount").value(5000000.00))
                .andExpect(jsonPath("$.data.branches[0].recursiveTotalAmount").value(6000000.00))
                .andExpect(jsonPath("$.data.branches[0].sharePercent").value(83.33))
                .andExpect(jsonPath("$.data.branches[0].rank").value(1))
                // BR_T2 = 2,000,000 own + 3,000,000 (BR_T3)
                .andExpect(jsonPath("$.data.branches[1].branchId").value("BR_T2"))
                .andExpect(jsonPath("$.data.branches[1].recursiveTotalAmount").value(5000000.00))
                .andExpect(jsonPath("$.data.branches[1].depth").value(1))
                .andExpect(jsonPath("$.data.branches[2].branchId").value("BR_T3"))
                .andExpect(jsonPath("$.data.branches[2].depth").value(2))
                .andExpect(jsonPath("$.data.branches[3].branchId").value("BR_T4"))
                .andExpect(jsonPath("$.data.branches[3].recursiveTotalAmount").value(1200000.00));
    }

    @Test
    @DisplayName("the report agrees with tinhTongDongGopDeQuy (US-11) on the same branch")
    void matchesRecursiveTotalOfUs11() throws Exception {
        String body = mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        BigDecimal reportTotal = new BigDecimal(
                body.split("\"branchId\":\"BR_T1\"")[1].split("\"recursiveTotalAmount\":")[1].split(",")[0]);
        // the request-scoped TenantFilter clears the context when the MockMvc call ends
        TenantContext.setClanId(CLAN);
        BigDecimal us11Total = branchContributionService.tinhTongDongGopDeQuy("BR_T1", null, null);

        assertThat(reportTotal).isEqualByComparingTo(us11Total);
        assertThat(us11Total).isEqualByComparingTo("6000000");
    }

    @Test
    @DisplayName("the split between cash and in-kind survives the roll-up")
    void splitsCashAndInKind() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.clanCashAmount").value(4200000.00))
                .andExpect(jsonPath("$.data.summary.clanInKindAmount").value(3000000.00))
                .andExpect(jsonPath("$.data.branches[0].recursiveCashAmount").value(3000000.00))
                .andExpect(jsonPath("$.data.branches[0].recursiveInKindAmount").value(3000000.00));
    }

    @Test
    @DisplayName("a branch without donations is still part of the comparison, with zeros")
    void includesEmptyBranch() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", secondEventId)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.branchCount").value(4))
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(700000.00))
                .andExpect(jsonPath("$.data.branches[0].branchId").value("BR_T4"))
                .andExpect(jsonPath("$.data.branches[0].sharePercent").value(100.00))
                .andExpect(jsonPath("$.data.branches[1].recursiveTotalAmount").value(0.00));
    }

    // ------------------------------------------------------------------ filters

    @Test
    @DisplayName("eventId scopes the report to one event")
    void filtersByEvent() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", eventId)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.filters.eventId").value(eventId))
                .andExpect(jsonPath("$.data.filters.eventName").value("Giỗ Tổ 2026"))
                // 1,000,000 + 2,000,000 + 3,000,000 + 500,000 (the 2025 row belongs to EVT_69_IT)
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(6500000.00));
    }

    @Test
    @DisplayName("year scopes the report to one contribution year")
    void filtersByYear() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("year", "2025")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.filters.year").value(2025))
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(500000.00))
                .andExpect(jsonPath("$.data.summary.branchCount").value(4));
    }

    @Test
    @DisplayName("branchId limits the report to that subtree")
    void scopesToBranchSubtree() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("branchId", "BR_T2")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.branches.length()").value(2))
                .andExpect(jsonPath("$.data.branches[0].branchId").value("BR_T2"))
                .andExpect(jsonPath("$.data.branches[1].branchId").value("BR_T3"))
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(5000000.00));
    }

    @Test
    @DisplayName("404: an unknown branch id inside the clan")
    void rejectsUnknownBranch() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("branchId", "BR_NOPE")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("404: an event of another clan")
    void rejectsForeignEvent() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", "EVT_69_FOREIGN")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("400: a non-numeric year")
    void rejectsMalformedYear() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("year", "abc")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ authorization

    @Test
    @DisplayName("403: a branch head sees only their own subtree, and other branches stay hidden")
    void branchHeadSeesOwnSubtree() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_69_BRANCH", "MEM_T2", SystemRoles.BRANCH_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.filters.scopedToOwner").value(true))
                .andExpect(jsonPath("$.data.branches.length()").value(2))
                .andExpect(jsonPath("$.data.branches[0].branchId").value("BR_T2"))
                .andExpect(jsonPath("$.data.branches[1].branchId").value("BR_T3"))
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(5000000.00));

        mockMvc.perform(get(PATH)
                        .param("branchId", "BR_T4")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_69_BRANCH", "MEM_T2", SystemRoles.BRANCH_HEAD))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("403: a plain member cannot read the clan-wide comparison")
    void rejectsPlainMember() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_69_MEMBER", "MEM_T1", SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("401: anonymous callers are rejected")
    void rejectsAnonymous() throws Exception {
        mockMvc.perform(get(PATH).header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isUnauthorized());
    }
    // ------------------------------------------------------------------ export (nút "Xuất PDF/Excel")

    @Test
    @DisplayName("export xlsx: 200, attachment named .xlsx, real workbook bytes")
    void exportsBranchReportAsExcel() throws Exception {
        byte[] body = mockMvc.perform(get(PATH + "/export")
                        .param("format", "xlsx")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string(
                        "Content-Disposition", org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.startsWith("attachment; filename=\"bao-cao-dong-gop-theo-nhanh-"),
                                org.hamcrest.Matchers.endsWith(".xlsx\""))))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(body, 0, 2, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("PK");
    }

    @Test
    @DisplayName("export pdf: 200 with a PDF document")
    void exportsBranchReportAsPdf() throws Exception {
        byte[] body = mockMvc.perform(get(PATH + "/export")
                        .param("format", "pdf")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(HEAD_ACCOUNT, null, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(body, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF");
    }

    @Test
    @DisplayName("export: a plain member is rejected, and the branch-head scope still applies")
    void exportGuardsAccessAndScope() throws Exception {
        mockMvc.perform(get(PATH + "/export")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_69_MEMBER", "MEM_T1", SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());

        String csv = new String(mockMvc.perform(get(PATH + "/export")
                        .param("format", "csv")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_69_BRANCH", "MEM_T2", SystemRoles.BRANCH_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);

        assertThat(csv).contains("Chi Hai").contains("Chi Hai - Nhánh 1");
        assertThat(csv).doesNotContain("Chi Ba");
    }
}
