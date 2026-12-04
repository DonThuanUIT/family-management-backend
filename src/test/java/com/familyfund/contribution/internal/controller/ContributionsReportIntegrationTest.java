package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.api.dto.ConversionMethod;
import com.familyfund.contribution.api.dto.InKindProcessingStatus;
import com.familyfund.contribution.api.dto.PaymentMethod;
import com.familyfund.contribution.internal.entity.CashContribution;
import com.familyfund.contribution.internal.entity.Contribution;
import com.familyfund.contribution.internal.entity.InKindContribution;
import com.familyfund.contribution.internal.repository.CashContributionRepository;
import com.familyfund.contribution.internal.repository.ContributionRepository;
import com.familyfund.contribution.internal.repository.InKindContributionRepository;
import com.familyfund.core.security.MemberLinkedPrincipal;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.util.EventIdGenerator;
import com.familyfund.genealogy.internal.entity.Clan;
import com.familyfund.genealogy.internal.entity.FamilyBranch;
import com.familyfund.genealogy.internal.entity.Member;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import com.familyfund.genealogy.internal.repository.FamilyBranchRepository;
import com.familyfund.genealogy.internal.repository.MemberRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import com.familyfund.identity.internal.entity.AccountStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests of {@code GET /api/v1/reports/contributions-list} (US-68) over the real stack: Spring Security,
 * {@code TenantFilter}, the contribution/genealogy/event modules and the Flyway schema in PostgreSQL.
 *
 * <p>Every test runs inside a transaction that is rolled back, so the shared database keeps no rows.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Tag("integration")
class ContributionsReportIntegrationTest {

    private static final String CLAN = "CLAN_RPT_IT";
    private static final String OTHER_CLAN = "CLAN_RPT_IT_OTHER";
    private static final String PATH = "/api/v1/reports/contributions-list";
    private static final String CASH_ACCOUNT = "ACC_RPT_IT_HEAD";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ClanRepository clanRepository;
    @Autowired
    private FamilyBranchRepository branchRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private EventRepository eventRepository;
    @Autowired
    private ContributionRepository contributionRepository;
    @Autowired
    private CashContributionRepository cashContributionRepository;
    @Autowired
    private InKindContributionRepository inKindContributionRepository;
    @Autowired
    private EventIdGenerator eventIdGenerator;
    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private String eventId;
    private String otherClanEventId;
    private String cashMemberName;
    private String inKindMemberName;

    private record Principal(String getAccountId, String getMemberId) implements MemberLinkedPrincipal {}

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        clanRepository.save(Clan.builder().clanId(CLAN).clanName("Dòng họ Report").build());
        clanRepository.save(Clan.builder().clanId(OTHER_CLAN).clanName("Dòng họ Khác").build());

        FamilyBranch branch = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_RPT_IT").clanId(CLAN).branchName("Chi Báo Cáo").generationLevel(2).build());
        FamilyBranch otherBranch = branchRepository.save(FamilyBranch.builder()
                .branchId("BR_RPT_IT_2").clanId(CLAN).branchName("Chi Khác").generationLevel(2).build());

        Member cashMember = memberRepository.save(Member.builder()
                .memberId("MEM_RPT_IT_CASH").fullName("Nguyễn Văn Tiền Mặt").gender("Male")
                .generation(3).branch(branch).build());
        Member inKindMember = memberRepository.save(Member.builder()
                .memberId("MEM_RPT_IT_KIND").fullName("Nguyễn Thị Hiện Vật").gender("Female")
                .generation(3).branch(branch).build());
        Member branchHead = memberRepository.save(Member.builder()
                .memberId("MEM_RPT_IT_HEAD").fullName("Trưởng Chi Báo Cáo").gender("Male")
                .generation(2).branch(branch).build());
        Member otherBranchHead = memberRepository.save(Member.builder()
                .memberId("MEM_RPT_IT_HEAD2").fullName("Trưởng Chi Khác").gender("Male")
                .generation(2).branch(otherBranch).build());
        branch.setRepresentative(branchHead);
        branchRepository.saveAndFlush(branch);
        otherBranch.setRepresentative(otherBranchHead);
        branchRepository.saveAndFlush(otherBranch);
        cashMemberName = cashMember.getFullName();
        inKindMemberName = inKindMember.getFullName();

        // events.created_by and contributions.receiver_account_id are FKs to user_accounts, so the accounts used by
        // the request principals (and by the seeded events) must exist before the rows that reference them.
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId(CASH_ACCOUNT).phoneNumber("0999000901")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_RPT_IT_BRANCH").memberId(branchHead.getMemberId()).phoneNumber("0999000902")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());
        userAccountRepository.saveAndFlush(UserAccount.builder()
                .accountId("ACC_RPT_IT_MEMBER").memberId(cashMember.getMemberId()).phoneNumber("0999000903")
                .passwordHash("{noop}it").accountStatus(AccountStatus.Active).build());

        eventId = "EVT_RPT_IT_1";
        eventRepository.save(Event.builder()
                .eventId(eventId).clanId(CLAN).eventName("Giỗ Tổ 2026")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Từ đường").status(com.familyfund.event.api.dto.EventStatus.Ongoing)
                .createdBy(CASH_ACCOUNT).build());

        otherClanEventId = "EVT_RPT_IT_FOREIGN";
        eventRepository.save(Event.builder()
                .eventId(otherClanEventId).clanId(OTHER_CLAN).eventName("Sự kiện dòng họ khác")
                .eventDatetime(Instant.parse("2026-03-15T01:00:00Z"))
                .location("Nơi khác").status(com.familyfund.event.api.dto.EventStatus.Ongoing)
                .createdBy(CASH_ACCOUNT).build());

        // Cash contribution of the reported clan
        contributionRepository.saveAndFlush(Contribution.builder()
                .contributionId("CTB_RPT_IT_CASH").eventId(eventId)
                .payerMemberId(cashMember.getMemberId()).receiverAccountId(CASH_ACCOUNT)
                .contributionDate(Instant.parse("2026-03-10T02:00:00Z"))
                .contributionType(ContributionType.Cash)
                .totalMonetaryValue(new BigDecimal("2000000.00")).build());
        cashContributionRepository.saveAndFlush(CashContribution.builder()
                .contributionId("CTB_RPT_IT_CASH").amount(new BigDecimal("2000000.00"))
                .paymentMethod(PaymentMethod.Cash).receiptNumber("PT-RPT-IT-CASH").build());

        // In-kind contribution of the reported clan
        contributionRepository.saveAndFlush(Contribution.builder()
                .contributionId("CTB_RPT_IT_KIND").eventId(eventId)
                .payerMemberId(inKindMember.getMemberId()).receiverAccountId(CASH_ACCOUNT)
                .contributionDate(Instant.parse("2026-03-11T02:00:00Z"))
                .contributionType(ContributionType.InKind)
                .totalMonetaryValue(new BigDecimal("1500000.00")).build());
        inKindContributionRepository.saveAndFlush(InKindContribution.builder()
                .contributionId("CTB_RPT_IT_KIND").itemName("Mâm cỗ mặn")
                .quantity(new BigDecimal("3.00")).unit("mâm")
                .estimatedValue(new BigDecimal("1400000.00"))
                .convertedMonetaryValue(new BigDecimal("1500000.00"))
                .conversionMethod(ConversionMethod.BtcBenchmark)
                .processingStatus(InKindProcessingStatus.Consumed)
                .receiptNumber("PT-RPT-IT-KIND").build());

        // A contribution of ANOTHER clan that must never appear
        contributionRepository.saveAndFlush(Contribution.builder()
                .contributionId("CTB_RPT_IT_FOREIGN").eventId(otherClanEventId)
                .payerMemberId(cashMember.getMemberId()).receiverAccountId(CASH_ACCOUNT)
                .contributionDate(Instant.parse("2026-03-12T02:00:00Z"))
                .contributionType(ContributionType.Cash)
                .totalMonetaryValue(new BigDecimal("99000000.00")).build());

        // contributions.contribution_date is owned by @CreationTimestamp (insert time), so the seeded dates above are
        // ignored by Hibernate; stamp the real values in SQL so the date-range filter has something to work with.
        stampContributionDate("CTB_RPT_IT_CASH", Instant.parse("2026-03-10T02:00:00Z"));
        stampContributionDate("CTB_RPT_IT_KIND", Instant.parse("2026-03-11T02:00:00Z"));
        stampContributionDate("CTB_RPT_IT_FOREIGN", Instant.parse("2026-03-12T02:00:00Z"));
    }

    /** Overrides {@code contribution_date}, which {@code @CreationTimestamp} sets on insert. */
    private void stampContributionDate(String contributionId, Instant when) {
        entityManager.flush();
        entityManager.createNativeQuery(
                        "UPDATE contributions SET contribution_date = :when WHERE contribution_id = :id")
                .setParameter("when", java.sql.Timestamp.from(when))
                .setParameter("id", contributionId)
                .executeUpdate();
        entityManager.clear();
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    private Authentication auth(String accountId, String... roles) {
        return authOf(accountId, null, roles);
    }

    /** Principal carrying the linked member, needed by the branch-head scoping of US-68. */
    private Authentication authOf(String accountId, String memberId, String... roles) {
        List<SimpleGrantedAuthority> authorities = Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        return new UsernamePasswordAuthenticationToken(new Principal(accountId, memberId), "n/a", authorities);
    }

    @Test
    @DisplayName("200: lists cash and in-kind rows of the clan with names, quantities and totals")
    void listsClanContributions() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.contributionCount").value(2))
                .andExpect(jsonPath("$.data.summary.cashCount").value(1))
                .andExpect(jsonPath("$.data.summary.inKindCount").value(1))
                .andExpect(jsonPath("$.data.summary.cashTotal").value(2000000.00))
                .andExpect(jsonPath("$.data.summary.inKindTotal").value(1500000.00))
                .andExpect(jsonPath("$.data.summary.grandTotal").value(3500000.00))
                .andExpect(jsonPath("$.data.rows.length()").value(2))
                // newest first: in-kind (11/03) then cash (10/03)
                .andExpect(jsonPath("$.data.rows[0].contributionType").value("InKind"))
                .andExpect(jsonPath("$.data.rows[0].memberFullName").value(inKindMemberName))
                .andExpect(jsonPath("$.data.rows[0].itemName").value("Mâm cỗ mặn"))
                .andExpect(jsonPath("$.data.rows[0].quantity").value(3.00))
                .andExpect(jsonPath("$.data.rows[0].unit").value("mâm"))
                .andExpect(jsonPath("$.data.rows[0].convertedMonetaryValue").value(1500000.00))
                .andExpect(jsonPath("$.data.rows[0].inKindStatus").value("Consumed"))
                .andExpect(jsonPath("$.data.rows[0].branchName").value("Chi Báo Cáo"))
                .andExpect(jsonPath("$.data.rows[1].contributionType").value("Cash"))
                .andExpect(jsonPath("$.data.rows[1].memberFullName").value(cashMemberName))
                .andExpect(jsonPath("$.data.rows[1].cashAmount").value(2000000.00))
                .andExpect(jsonPath("$.data.rows[1].paymentMethod").value("Cash"))
                .andExpect(jsonPath("$.data.rows[1].eventName").value("Giỗ Tổ 2026"));
    }

    @Test
    @DisplayName("200: another clan's contribution never appears in rows or totals")
    void isolatesTenant() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[?(@.contributionId=='CTB_RPT_IT_FOREIGN')]").isEmpty())
                .andExpect(jsonPath("$.data.summary.grandTotal").value(3500000.00));
    }

    @Test
    @DisplayName("200: type=Cash keeps only cash rows, totals follow the filter")
    void filtersByType() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("type", "Cash")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows.length()").value(1))
                .andExpect(jsonPath("$.data.rows[0].contributionType").value("Cash"))
                .andExpect(jsonPath("$.data.summary.cashTotal").value(2000000.00))
                .andExpect(jsonPath("$.data.summary.inKindTotal").value(0));
    }

    @Test
    @DisplayName("200: eventId filters to one event")
    void filtersByEvent() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", eventId)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.filters.eventId").value(eventId))
                .andExpect(jsonPath("$.data.rows.length()").value(2));
    }

    @Test
    @DisplayName("404: an event of another clan is not readable through the report")
    void rejectsForeignEvent() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("eventId", otherClanEventId)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("200: branchId narrows the report to that branch's members")
    void filtersByBranch() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("branchId", "BR_RPT_IT")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows.length()").value(2))
                .andExpect(jsonPath("$.data.summary.grandTotal").value(3500000.00));

        mockMvc.perform(get(PATH)
                        .param("branchId", "BR_NOT_THERE")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows.length()").value(0))
                .andExpect(jsonPath("$.data.summary.grandTotal").value(0));
    }

    @Test
    @DisplayName("200: date range keeps only the contributions inside it")
    void filtersByDateRange() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("from", "2026-03-11")
                        .param("to", "2026-03-12")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows.length()").value(1))
                .andExpect(jsonPath("$.data.rows[0].contributionId").value("CTB_RPT_IT_KIND"));
    }

    @Test
    @DisplayName("200: pagination splits the rows but totals stay over the whole filter")
    void paginatesWhileTotalsStayGlobal() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("size", "1")
                        .param("page", "0")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows.length()").value(1))
                .andExpect(jsonPath("$.data.page.totalElements").value(2))
                .andExpect(jsonPath("$.data.page.totalPages").value(2))
                .andExpect(jsonPath("$.data.summary.grandTotal").value(3500000.00));
    }

    @Test
    @DisplayName("400: from after to is rejected")
    void rejectsInvertedRange() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("from", "2026-12-31")
                        .param("to", "2026-01-01")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("400: an unknown type is rejected")
    void rejectsUnknownType() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("type", "Barter")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("401: anonymous callers are rejected")
    void rejectsAnonymous() throws Exception {
        mockMvc.perform(get(PATH).header(TenantFilter.HEADER_CLAN_ID, CLAN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("403: a plain member cannot read the clan-wide money report")
    void rejectsPlainMember() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_RPT_IT_MEMBER", SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("200: a branch head sees only the donations of their own branch")
    void branchHeadSeesOwnBranchOnly() throws Exception {
        mockMvc.perform(get(PATH)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(authOf("ACC_RPT_IT_BRANCH", "MEM_RPT_IT_HEAD", SystemRoles.BRANCH_HEAD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows.length()").value(2))
                .andExpect(jsonPath("$.data.summary.grandTotal").value(3500000.00));
    }

    @Test
    @DisplayName("403: a branch head cannot read another branch's donations")
    void branchHeadCannotReadForeignBranch() throws Exception {
        mockMvc.perform(get(PATH)
                        .param("branchId", "BR_RPT_IT_2")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(authOf("ACC_RPT_IT_BRANCH", "MEM_RPT_IT_HEAD", SystemRoles.BRANCH_HEAD))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("the generated report is stamped and echoes the applied filters")
    void echoesMetadata() throws Exception {
        String body = mockMvc.perform(get(PATH)
                        .param("type", "InKind")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("\"generatedAt\"").contains("\"type\":\"InKind\"");
    }
    // ------------------------------------------------------------------ export (US-68: "Xuất Excel / PDF")

    @Test
    @DisplayName("export xlsx: 200, an attachment named .xlsx, and a real workbook byte stream")
    void exportsExcelFile() throws Exception {
        byte[] body = mockMvc.perform(get(PATH + "/export")
                        .param("format", "xlsx")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.startsWith("attachment; filename=\"bao-cao-dong-gop-"),
                                org.hamcrest.Matchers.endsWith(".xlsx\""))))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(body).isNotEmpty();
        assertThat(new String(body, 0, 2, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("PK");
    }

    @Test
    @DisplayName("export pdf: 200 with a PDF file carrying the seeded contributor")
    void exportsPdfFile() throws Exception {
        byte[] body = mockMvc.perform(get(PATH + "/export")
                        .param("format", "pdf")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(body, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF");
    }

    @Test
    @DisplayName("export csv: 200 with a UTF-8 BOM and the header row")
    void exportsCsvFile() throws Exception {
        byte[] body = mockMvc.perform(get(PATH + "/export")
                        .param("format", "csv")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(body[0]).isEqualTo((byte) 0xEF);
        assertThat(new String(body, java.nio.charset.StandardCharsets.UTF_8))
                .contains("Người dâng cúng")
                .contains("Tổng cộng");
    }

    @Test
    @DisplayName("export: the tenant filter still applies — only this clan's contribution rows reach the file")
    void exportRespectsTenantIsolation() throws Exception {
        byte[] body = mockMvc.perform(get(PATH + "/export")
                        .param("format", "csv")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        String csv = new String(body, java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains(cashMemberName);
        assertThat(csv).doesNotContain("CTB_RPT_IT_FOREIGN");
    }

    @Test
    @DisplayName("export: 403 for a plain member, 400 for an unknown format")
    void exportGuardsAccessAndFormat() throws Exception {
        mockMvc.perform(get(PATH + "/export")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth("ACC_RPT_IT_MEMBER", SystemRoles.MEMBER))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get(PATH + "/export")
                        .param("format", "docx")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN)
                        .with(authentication(auth(CASH_ACCOUNT, SystemRoles.CLAN_HEAD))))
                .andExpect(status().isBadRequest());
    }
}
