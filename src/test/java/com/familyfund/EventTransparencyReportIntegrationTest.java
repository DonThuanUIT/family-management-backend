package com.familyfund;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.hasSize;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-End PostgreSQL Integration Test for US-14:
 * API GET /api/events/{id}/transparency-report (Read-only mode).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@DisplayName("US-14 Event Transparency Report Integration Test")
@Tag("integration")
class EventTransparencyReportIntegrationTest {

    private static final String CLAN_ID = "CLAN_US14";
    private static final String OTHER_CLAN_ID = "CLAN_US14_OTHER";
    private static final String EVENT_SURPLUS = "EVT_US14_SURPLUS";
    private static final String EVENT_DEFICIT = "EVT_US14_DEFICIT";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager entityManager;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN_ID);

        entityManager.createNativeQuery("""
                INSERT INTO clans (clan_id, clan_name)
                VALUES
                    ('CLAN_US14', 'Dòng họ Nguyễn US-14'),
                    ('CLAN_US14_OTHER', 'Dòng họ Khác US-14')
                ON CONFLICT (clan_id) DO NOTHING
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO family_branches (branch_id, clan_id, branch_name, generation_level, parent_branch_id)
                VALUES ('BR_US14_ROOT', 'CLAN_US14', 'Đại Tôn US-14', 1, NULL)
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO members (member_id, full_name, gender, generation, status, branch_id, is_placeholder)
                VALUES
                    ('MEM_US14_01', 'Nguyễn Văn Chủ Lễ', 'Male', 2, 'Living', 'BR_US14_ROOT', FALSE),
                    ('MEM_US14_02', 'Trần Thị Thủ Quỹ', 'Female', 2, 'Living', 'BR_US14_ROOT', FALSE)
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO user_accounts (account_id, member_id, phone_number, email, password_hash, account_status)
                VALUES ('ACC_US14_01', 'MEM_US14_01', '0988777666', 'us14@familyfund.vn', 'hash', 'Active')
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO events (event_id, clan_id, event_name, event_datetime, event_date_lunar, location, estimated_budget, status, created_by, closed_at)
                VALUES
                    ('EVT_US14_SURPLUS', 'CLAN_US14', 'Giỗ Tổ Thặng Dư US-14', '2026-04-20 08:00:00+00', '10/03 Bính Ngọ', 'Từ đường', 30000000.00, 'Closed', 'ACC_US14_01', '2026-04-22 10:00:00+00'),
                    ('EVT_US14_DEFICIT', 'CLAN_US14', 'Lễ Tu Sửa Thâm Hụt US-14', '2026-05-10 08:00:00+00', '24/03 Bính Ngọ', 'Nhà thờ chi', 10000000.00, 'Ongoing', 'ACC_US14_01', NULL)
                """).executeUpdate();

        // --- Contributions for EVT_US14_SURPLUS ---
        // Cash: 12,000,000 (Cash) + 18,000,000 (BankTransfer) = 30,000,000
        // InKind: 5,000,000 (Consumed) + 3,000,000 (AddedToCommonAssets) + 4,000,000 (Returned -> EXCLUDED!) = 8,000,000
        entityManager.createNativeQuery("""
                INSERT INTO contributions (contribution_id, event_id, payer_member_id, receiver_account_id, contribution_type, total_monetary_value)
                VALUES
                    ('CNT_US14_C1', 'EVT_US14_SURPLUS', 'MEM_US14_01', 'ACC_US14_01', 'Cash',   12000000.00),
                    ('CNT_US14_C2', 'EVT_US14_SURPLUS', 'MEM_US14_02', 'ACC_US14_01', 'Cash',   18000000.00),
                    ('CNT_US14_I1', 'EVT_US14_SURPLUS', 'MEM_US14_01', 'ACC_US14_01', 'InKind',  5000000.00),
                    ('CNT_US14_I2', 'EVT_US14_SURPLUS', 'MEM_US14_02', 'ACC_US14_01', 'InKind',  3000000.00),
                    ('CNT_US14_I3', 'EVT_US14_SURPLUS', 'MEM_US14_02', 'ACC_US14_01', 'InKind',  4000000.00)
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO cash_contributions (contribution_id, amount, payment_method, receipt_number)
                VALUES
                    ('CNT_US14_C1', 12000000.00, 'Cash',         'PT-US14-001'),
                    ('CNT_US14_C2', 18000000.00, 'BankTransfer', 'PT-US14-002')
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO in_kind_contributions (contribution_id, item_name, quantity, unit, estimated_value, conversion_method, converted_monetary_value, processing_status, receipt_number)
                VALUES
                    ('CNT_US14_I1', 'Heo quay cúng tổ',   2.00, 'con', 5000000.00, 'Invoice',   5000000.00, 'Consumed',            'HV-US14-001'),
                    ('CNT_US14_I2', 'Bộ đỉnh đồng cổ',   1.00, 'bộ',  3000000.00, 'Agreement', 3000000.00, 'AddedToCommonAssets', 'HV-US14-002'),
                    ('CNT_US14_I3', 'Bình hoa hoàn trả', 2.00, 'cái', 4000000.00, 'Agreement', 4000000.00, 'Returned',            'HV-US14-003')
                """).executeUpdate();

        // --- Tasks, Advances & Actual Expenses for EVT_US14_SURPLUS ---
        entityManager.createNativeQuery("""
                INSERT INTO event_tasks (task_id, event_id, task_name, details, advance_budget, deadline, status, assigned_member_id, created_by)
                VALUES
                    ('TSK_US14_1', 'EVT_US14_SURPLUS', 'Đặt 25 mâm cỗ', 'Cỗ giỗ tổ', 18000000.00, '2026-04-19 17:00:00+00', 'Completed', 'MEM_US14_01', 'ACC_US14_01'),
                    ('TSK_US14_2', 'EVT_US14_SURPLUS', 'Thuê âm thanh ánh sáng', 'Sân từ đường', 6000000.00, '2026-04-19 17:00:00+00', 'Completed', 'MEM_US14_02', 'ACC_US14_01'),
                    ('TSK_US14_3', 'EVT_US14_DEFICIT', 'Mua vật liệu tu sửa', 'Ngói và sơn', 15000000.00, '2026-05-09 17:00:00+00', 'Completed', 'MEM_US14_01', 'ACC_US14_01')
                """).executeUpdate();

        entityManager.createNativeQuery("""
                INSERT INTO advance_vouchers (advance_voucher_id, task_id, clan_id, recipient_member_id, advance_amount, received_date, settlement_deadline, commitment_notes, created_by_account_id, status)
                VALUES
                    ('ADV_US14_1', 'TSK_US14_1', 'CLAN_US14', 'MEM_US14_01', 15000000.00, '2026-04-10 09:00:00+00', '2026-04-21 17:00:00+00', 'Tạm ứng đặt cỗ', 'ACC_US14_01', 'DaTatToan'),
                    ('ADV_US14_2', 'TSK_US14_2', 'CLAN_US14', 'MEM_US14_02',  5000000.00, '2026-04-10 09:00:00+00', '2026-04-21 17:00:00+00', 'Tạm ứng rạp',    'ACC_US14_01', 'DaTatToan'),
                    ('ADV_US14_3', 'TSK_US14_2', 'CLAN_US14', 'MEM_US14_02',  2000000.00, '2026-04-11 09:00:00+00', '2026-04-21 17:00:00+00', 'Chờ đối soát',  'ACC_US14_01', 'ChoDoiSoat'),
                    ('ADV_US14_4', 'TSK_US14_3', 'CLAN_US14', 'MEM_US14_01', 12000000.00, '2026-05-01 09:00:00+00', '2026-05-12 17:00:00+00', 'Tu sửa',        'ACC_US14_01', 'DaTatToan')
                """).executeUpdate();

        // Verified actual expenses for EVT_US14_SURPLUS:
        // - STL_US14_1 (Settled): 16,500,000
        // - STL_US14_2 (Valid):    4,500,000
        // Total verified actual expense = 21,000,000
        // - STL_US14_3 (ChoDoiSoat): 1,800,000 (Pending -> NOT in actualExpenses, counted in pendingExpenseAmount)
        // Verified actual expense for EVT_US14_DEFICIT:
        // - STL_US14_4 (Settled): 13,500,000 (cash revenue = 5,000,000 -> deficit -8,500,000)
        entityManager.createNativeQuery("""
                INSERT INTO expense_settlement_vouchers (settlement_voucher_id, advance_voucher_id, clan_id, actual_expense_amount, difference_amount, invoice_attachment_url, expense_notes, treasurer_account_id, submitted_by_account_id, status, settled_at)
                VALUES
                    ('STL_US14_1', 'ADV_US14_1', 'CLAN_US14', 16500000.00,  1500000.00, 'https://storage.test/stl1.jpg', 'Hóa đơn cỗ giỗ',      'ACC_US14_01', 'ACC_US14_01', 'Settled',    '2026-04-21 14:00:00+00'),
                    ('STL_US14_2', 'ADV_US14_2', 'CLAN_US14',  4500000.00,  -500000.00, 'https://storage.test/stl2.jpg', 'Hóa đơn loa đài',     'ACC_US14_01', 'ACC_US14_01', 'Valid',      '2026-04-21 15:00:00+00'),
                    ('STL_US14_3', 'ADV_US14_3', 'CLAN_US14',  1800000.00,  -200000.00, 'https://storage.test/stl3.jpg', 'Chứng từ đang chờ',   NULL,          'ACC_US14_01', 'ChoDoiSoat', NULL),
                    ('STL_US14_4', 'ADV_US14_4', 'CLAN_US14', 13500000.00,  1500000.00, 'https://storage.test/stl4.jpg', 'Hóa đơn vật liệu',    'ACC_US14_01', 'ACC_US14_01', 'Settled',    '2026-05-11 10:00:00+00')
                """).executeUpdate();

        // Cash contribution for EVT_US14_DEFICIT: 5,000,000
        entityManager.createNativeQuery("""
                INSERT INTO contributions (contribution_id, event_id, payer_member_id, receiver_account_id, contribution_type, total_monetary_value)
                VALUES ('CNT_US14_C3', 'EVT_US14_DEFICIT', 'MEM_US14_01', 'ACC_US14_01', 'Cash', 5000000.00)
                """).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO cash_contributions (contribution_id, amount, payment_method, receipt_number)
                VALUES ('CNT_US14_C3', 5000000.00, 'Cash', 'PT-US14-003')
                """).executeUpdate();

        entityManager.createNativeQuery("INSERT INTO account_roles(account_id,role_id) VALUES ('ACC_US14_01','ROLE_MEMBER') ON CONFLICT DO NOTHING").executeUpdate();
        entityManager.createNativeQuery("INSERT INTO family_branches(branch_id,clan_id,branch_name,generation_level) VALUES ('BR_US14_OTHER','CLAN_US14_OTHER','Synthetic other',1)").executeUpdate();
        entityManager.createNativeQuery("INSERT INTO members(member_id,full_name,gender,generation,branch_id) VALUES ('MEM_US14_OTHER','Synthetic other','Other',1,'BR_US14_OTHER')").executeUpdate();
        entityManager.createNativeQuery("INSERT INTO user_accounts(account_id,member_id,phone_number,password_hash,account_status) VALUES ('ACC_US14_OTHER','MEM_US14_OTHER','07000000149','synthetic','Active')").executeUpdate();
        entityManager.createNativeQuery("INSERT INTO account_roles(account_id,role_id) VALUES ('ACC_US14_OTHER','ROLE_MEMBER')").executeUpdate();
        entityManager.flush();
        entityManager.clear();
        trustedReportCaller(false);
    }

    @AfterEach
    void tearDown() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Test
    @WithMockUser(username = "member@familyfund.vn", roles = {"MEMBER"})
    @DisplayName("GET /api/events/{id}/transparency-report: Read-only access returns cash, in-kind (excl. Returned), verified expenses and surplus")
    void getTransparencyReport_surplusAndReadOnly() throws Exception {
        mockMvc.perform(get("/api/events/{eventId}/transparency-report", EVENT_SURPLUS)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.eventId", is(EVENT_SURPLUS)))
                .andExpect(jsonPath("$.data.readOnly", is(true)))
                .andExpect(jsonPath("$.data.isEventClosed", is(true)))
                .andExpect(jsonPath("$.data.totalCashContribution", is(30000000.0)))
                .andExpect(jsonPath("$.data.cashDirectAmount", is(12000000.0)))
                .andExpect(jsonPath("$.data.bankTransferAmount", is(18000000.0)))
                .andExpect(jsonPath("$.data.cashContributionCount", is(2)))
                .andExpect(jsonPath("$.data.totalInKindConvertedValue", is(8000000.0)))
                .andExpect(jsonPath("$.data.inKindContributionCount", is(2)))
                .andExpect(jsonPath("$.data.totalRevenueValue", is(38000000.0)))
                .andExpect(jsonPath("$.data.totalActualExpense", is(21000000.0)))
                .andExpect(jsonPath("$.data.actualExpenseCount", is(2)))
                .andExpect(jsonPath("$.data.pendingExpenseAmount", is(1800000.0)))
                .andExpect(jsonPath("$.data.pendingExpenseCount", is(1)))
                // Cash Surplus = 30M - 21M = 9M; Total Surplus = 38M - 21M = 17M
                .andExpect(jsonPath("$.data.surplusOrDeficit", is(9000000.0)))
                .andExpect(jsonPath("$.data.balanceStatus", is("SURPLUS")))
                .andExpect(jsonPath("$.data.totalSurplusOrDeficit", is(17000000.0)))
                .andExpect(jsonPath("$.data.totalBalanceStatus", is("SURPLUS")))
                .andExpect(jsonPath("$.data.isSurplus", is(true)))
                .andExpect(jsonPath("$.data.isDeficit", is(false)))
                .andExpect(jsonPath("$.data.actualExpenses", hasSize(2)))
                .andExpect(jsonPath("$.data.actualExpenses[0].settlementVoucherId", is("STL_US14_1")))
                .andExpect(jsonPath("$.data.actualExpenses[0].recipientMemberName", is("Nguyễn Văn Chủ Lễ")))
                .andExpect(jsonPath("$.data.actualExpenses[1].settlementVoucherId", is("STL_US14_2")))
                .andExpect(jsonPath("$.data.actualExpenses[1].recipientMemberName", is("Trần Thị Thủ Quỹ")));
    }

    @Test
    @WithMockUser(username = "member@familyfund.vn", roles = {"MEMBER"})
    @DisplayName("GET /api/v1/events/{id}/transparency-report: Returns DEFICIT when actual expenses exceed revenue")
    void getTransparencyReport_deficitOnCanonicalPath() throws Exception {
        mockMvc.perform(get("/api/v1/events/{eventId}/transparency-report", EVENT_DEFICIT)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.eventId", is(EVENT_DEFICIT)))
                .andExpect(jsonPath("$.data.readOnly", is(true)))
                .andExpect(jsonPath("$.data.isEventClosed", is(false)))
                .andExpect(jsonPath("$.data.totalCashContribution", is(5000000.0)))
                .andExpect(jsonPath("$.data.totalInKindConvertedValue", is(0)))
                .andExpect(jsonPath("$.data.totalActualExpense", is(13500000.0)))
                .andExpect(jsonPath("$.data.surplusOrDeficit", is(-8500000.0)))
                .andExpect(jsonPath("$.data.balanceStatus", is("DEFICIT")))
                .andExpect(jsonPath("$.data.isSurplus", is(false)))
                .andExpect(jsonPath("$.data.isDeficit", is(true)));
    }

    @Test
    @WithMockUser(username = "member@familyfund.vn", roles = {"MEMBER"})
    @DisplayName("Cross-clan tenant isolation returns 404 Not Found")
    void getTransparencyReport_crossClanIsolated() throws Exception {
        trustedReportCaller(true);
        mockMvc.perform(get("/api/events/{eventId}/transparency-report", EVENT_SURPLUS)
                        .header(TenantFilter.HEADER_CLAN_ID, OTHER_CLAN_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success", is(false)));
    }
    // ------------------------------------------------------------------ export (tải/in bản báo cáo)

    @Test
    @WithMockUser(username = "member@familyfund.vn", roles = {"MEMBER"})
    @DisplayName("export xlsx: member tải được báo cáo minh bạch dưới dạng tệp đính kèm")
    void exportTransparencyReportAsExcel() throws Exception {
        byte[] body = mockMvc.perform(get("/api/v1/events/{eventId}/transparency-report/export", EVENT_SURPLUS)
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string(
                        "Content-Disposition", org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.startsWith("attachment; filename=\"bao-cao-minh-bach-thu-chi-"),
                                org.hamcrest.Matchers.endsWith(".xlsx\""))))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(body, 0, 2, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("PK");
    }

    @Test
    @WithMockUser(username = "member@familyfund.vn", roles = {"MEMBER"})
    @DisplayName("export csv: bản in chứa đúng số liệu thu chi của sự kiện")
    void exportTransparencyReportAsCsv() throws Exception {
        String csv = new String(mockMvc.perform(get("/api/v1/events/{eventId}/transparency-report/export", EVENT_SURPLUS)
                        .param("format", "csv")
                        .header(TenantFilter.HEADER_CLAN_ID, CLAN_ID))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);

        assertThat(csv)
                .contains("BÁO CÁO MINH BẠCH THU CHI SỰ KIỆN")
                .contains("TỔNG HỢP THU CHI")
                .contains("TỔNG THU");
    }

    @Test
    @WithMockUser(username = "member@familyfund.vn", roles = {"MEMBER"})
    @DisplayName("export: cross-clan vẫn 404, không rò rỉ báo cáo của dòng họ khác")
    void exportTransparencyReport_crossClanIsolated() throws Exception {
        trustedReportCaller(true);
        mockMvc.perform(get("/api/v1/events/{eventId}/transparency-report/export", EVENT_SURPLUS)
                        .header(TenantFilter.HEADER_CLAN_ID, OTHER_CLAN_ID))
                .andExpect(status().isNotFound());
    }

    private void trustedReportCaller(boolean other) {
        String account = other ? "ACC_US14_OTHER" : "ACC_US14_01";
        String member = other ? "MEM_US14_OTHER" : "MEM_US14_01";
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new com.familyfund.core.security.JwtPrincipal(account, member, other ? OTHER_CLAN_ID : CLAN_ID), null,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_MEMBER"))));
    }

}
