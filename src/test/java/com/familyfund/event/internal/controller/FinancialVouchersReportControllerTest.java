package com.familyfund.event.internal.controller;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.export.ExportFile;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.dto.response.FinancialVoucherRow;
import com.familyfund.event.internal.dto.response.FinancialVouchersReportResponse;
import com.familyfund.event.internal.dto.response.FinancialVouchersReportSummary;
import com.familyfund.event.internal.service.FinancialVouchersReportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web-layer tests of {@link FinancialVouchersReportController} (US-70): the JSON contract of the voucher ledger, the
 * guard rails (eventId required, voucherType validated, paging parsed) and the file export headers.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class FinancialVouchersReportControllerTest {

    private static final String PATH = "/api/v1/reports/financial-vouchers";

    private MockMvc mockMvc;

    @Mock
    private FinancialVouchersReportService financialVouchersReportService;

    @InjectMocks
    private FinancialVouchersReportController controller;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private FinancialVouchersReportResponse response() {
        FinancialVoucherRow advance = new FinancialVoucherRow(
                "Advance", "ADV_1", "ADV_1", Instant.parse("2026-03-01T02:00:00Z"),
                "MEM_RECIPIENT", "Lê Văn Nhận", new BigDecimal("2000000.00"), "PendingSettlement", false,
                "Mua hương nến", null, null, null, Instant.parse("2026-12-31T02:00:00Z"));
        FinancialVoucherRow contribution = new FinancialVoucherRow(
                "Contribution", "CTB_1", "PT-001", Instant.parse("2026-03-03T02:00:00Z"),
                "MEM_DONOR", "Lê Thị Mai", new BigDecimal("3000000.00"), "Received", true,
                "Giỗ Tổ 2026", "Cash", null, null, null);
        FinancialVouchersReportSummary summary = new FinancialVouchersReportSummary(
                new BigDecimal("4500000.00"), new BigDecimal("3000000.00"), new BigDecimal("1500000.00"),
                new BigDecimal("1800000.00"), new BigDecimal("1200000.00"), new BigDecimal("2700000.00"),
                "SURPLUS", false, 2, 1, 1, 0,
                List.of(new FinancialVouchersReportSummary.TypeTotal("Advance", 1, new BigDecimal("2000000.00"), 0),
                        new FinancialVouchersReportSummary.TypeTotal("Contribution", 1, new BigDecimal("3000000.00"), 1)));
        return new FinancialVouchersReportResponse(
                Instant.parse("2026-03-12T03:00:00Z"),
                new FinancialVouchersReportResponse.EventRef("EVT_70", "Giỗ Tổ 2026", "CLAN_70",
                        EventStatus.Ongoing, Instant.parse("2026-03-15T01:00:00Z"), null, "Từ đường"),
                new FinancialVouchersReportResponse.ReportFilters(null),
                summary,
                List.of(advance, contribution),
                new FinancialVouchersReportResponse.PageMeta(0, 50, 2, 1));
    }

    @Test
    @DisplayName("200: the voucher ledger, the balance summary and the event header are serialised as documented")
    void returnsLedger() throws Exception {
        when(financialVouchersReportService.getFinancialVouchers(eq("EVT_70"), isNull(), eq(0), eq(50)))
                .thenReturn(response());

        mockMvc.perform(get(PATH).param("eventId", "EVT_70"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.event.eventId").value("EVT_70"))
                .andExpect(jsonPath("$.data.summary.totalIncome").value(4500000.00))
                .andExpect(jsonPath("$.data.summary.totalExpense").value(1800000.00))
                .andExpect(jsonPath("$.data.summary.pendingExpense").value(1200000.00))
                .andExpect(jsonPath("$.data.summary.balance").value(2700000.00))
                .andExpect(jsonPath("$.data.summary.balanceStatus").value("SURPLUS"))
                .andExpect(jsonPath("$.data.summary.byType.length()").value(2))
                .andExpect(jsonPath("$.data.vouchers.length()").value(2))
                .andExpect(jsonPath("$.data.vouchers[0].voucherType").value("Advance"))
                .andExpect(jsonPath("$.data.vouchers[0].settled").value(false))
                .andExpect(jsonPath("$.data.vouchers[1].voucherCode").value("PT-001"))
                .andExpect(jsonPath("$.data.page.totalElements").value(2));
    }

    @Test
    @DisplayName("voucherType and paging parameters are forwarded")
    void forwardsFilters() throws Exception {
        when(financialVouchersReportService.getFinancialVouchers(eq("EVT_70"), eq("Contribution"), eq(2), eq(10)))
                .thenReturn(response());

        mockMvc.perform(get(PATH)
                        .param("eventId", "EVT_70")
                        .param("voucherType", "Contribution")
                        .param("page", "2")
                        .param("size", "10"))
                .andExpect(status().isOk());

        verify(financialVouchersReportService).getFinancialVouchers("EVT_70", "Contribution", 2, 10);
    }

    @Test
    @DisplayName("size is capped at 200 and a negative page falls back to 0")
    void capsPaging() throws Exception {
        when(financialVouchersReportService.getFinancialVouchers(eq("EVT_70"), isNull(), eq(0), eq(200)))
                .thenReturn(response());

        mockMvc.perform(get(PATH).param("eventId", "EVT_70").param("page", "-3").param("size", "5000"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("400: a malformed page or size names the parameter instead of failing with a 500")
    void rejectsMalformedPaging() throws Exception {
        mockMvc.perform(get(PATH).param("eventId", "EVT_70").param("page", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("'page'")));

        mockMvc.perform(get(PATH).param("eventId", "EVT_70").param("size", "x"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("'size'")));
    }

    @Test
    @DisplayName("400: a missing eventId, 400: an unknown voucher type, 404: an unknown event")
    void propagatesServiceErrors() throws Exception {
        when(financialVouchersReportService.getFinancialVouchers(isNull(), isNull(), eq(0), eq(50)))
                .thenThrow(new BadRequestException("Tham số 'eventId' là bắt buộc"));
        when(financialVouchersReportService.getFinancialVouchers(eq("EVT_70"), eq("Receipt"), eq(0), eq(50)))
                .thenThrow(new BadRequestException("Loại chứng từ không hợp lệ"));
        when(financialVouchersReportService.getFinancialVouchers(eq("EVT_404"), isNull(), eq(0), eq(50)))
                .thenThrow(new ResourceNotFoundException("Event not found with ID: EVT_404"));

        mockMvc.perform(get(PATH)).andExpect(status().isBadRequest());
        mockMvc.perform(get(PATH).param("eventId", "EVT_70").param("voucherType", "Receipt"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(PATH).param("eventId", "EVT_404")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("export: serves the file as an attachment with the requested MIME type")
    void exportsFile() throws Exception {
        byte[] bytes = {0x50, 0x4B, 0x03, 0x04};
        when(financialVouchersReportService.exportFinancialVouchers(eq("EVT_70"), isNull(), eq("xlsx")))
                .thenReturn(new ExportFile(bytes, "bang-ke-chung-tu-tai-chinh-20261205-1200.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        mockMvc.perform(get(PATH + "/export").param("eventId", "EVT_70"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"bang-ke-chung-tu-tai-chinh-20261205-1200.xlsx\""))
                .andExpect(content().bytes(bytes));
    }

    @Test
    @DisplayName("405: the ledger is read-only")
    void rejectsPost() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isMethodNotAllowed());
    }
}