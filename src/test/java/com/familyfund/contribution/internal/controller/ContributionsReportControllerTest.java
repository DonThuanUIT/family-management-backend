package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.api.dto.ContributionType;
import com.familyfund.contribution.internal.dto.response.ContributionReportRow;
import com.familyfund.contribution.internal.dto.response.ContributionsReportExportFile;
import com.familyfund.contribution.internal.dto.response.ContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.ContributionsReportSummary;
import com.familyfund.contribution.internal.service.ContributionsReportService;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.exception.ResourceNotFoundException;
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
import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
 * Web-layer tests of {@link ContributionsReportController} (US-68): the response contract, filter pass-through,
 * pagination guard rails and the 400 branches.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class ContributionsReportControllerTest {

    private static final String PATH = "/api/v1/reports/contributions-list";

    private MockMvc mockMvc;

    @Mock
    private ContributionsReportService contributionsReportService;

    @InjectMocks
    private ContributionsReportController controller;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private ContributionsReportResponse response() {
        ContributionReportRow cashRow = new ContributionReportRow(
                "CTB_CASH_1", Instant.parse("2026-03-10T02:00:00Z"), "EVT_1", "Giỗ Tổ 2026",
                "MEM_1", "Nguyễn Văn An", "BR_1", "Chi Một", ContributionType.Cash,
                new BigDecimal("2000000.00"), "BankTransfer", "PT-20260310-AAAAAA",
                null, null, null, null, null, null, null,
                new BigDecimal("2000000.00"));
        ContributionReportRow inKindRow = new ContributionReportRow(
                "CTB_KIND_1", Instant.parse("2026-03-11T02:00:00Z"), "EVT_1", "Giỗ Tổ 2026",
                "MEM_2", "Nguyễn Thị Bình", "BR_2", "Chi Hai", ContributionType.InKind,
                null, null, "PT-20260311-BBBBBB",
                "Mâm cỗ mặn", new BigDecimal("3.00"), "mâm",
                new BigDecimal("1400000.00"), new BigDecimal("1500000.00"), "BtcBenchmark", "Consumed",
                new BigDecimal("1500000.00"));

        return new ContributionsReportResponse(
                Instant.parse("2026-11-15T00:00:00Z"),
                new ContributionsReportResponse.ReportFilters(null, LocalDate.of(2026, 1, 1),
                        LocalDate.of(2026, 12, 31), null, null),
                new ContributionsReportSummary(2, 1, 1, new BigDecimal("2000000.00"),
                        new BigDecimal("1500000.00"), new BigDecimal("3500000.00")),
                List.of(cashRow, inKindRow),
                new ContributionsReportResponse.PageMeta(0, 20, 2, 1));
    }

    @Test
    @DisplayName("GET /api/v1/reports/contributions-list - 200 with rows, summary and pagination")
    void list_Returns200() throws Exception {
        when(contributionsReportService.getContributionsList(isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(20)))
                .thenReturn(response());

        mockMvc.perform(get(PATH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Kết xuất danh sách đóng góp thành công"))
                .andExpect(jsonPath("$.data.summary.grandTotal").value(3500000.00))
                .andExpect(jsonPath("$.data.summary.cashTotal").value(2000000.00))
                .andExpect(jsonPath("$.data.summary.inKindTotal").value(1500000.00))
                .andExpect(jsonPath("$.data.summary.contributionCount").value(2))
                .andExpect(jsonPath("$.data.page.totalElements").value(2))
                // cash row
                .andExpect(jsonPath("$.data.rows[0].contributionType").value("Cash"))
                .andExpect(jsonPath("$.data.rows[0].memberFullName").value("Nguyễn Văn An"))
                .andExpect(jsonPath("$.data.rows[0].cashAmount").value(2000000.00))
                .andExpect(jsonPath("$.data.rows[0].paymentMethod").value("BankTransfer"))
                // in-kind row
                .andExpect(jsonPath("$.data.rows[1].contributionType").value("InKind"))
                .andExpect(jsonPath("$.data.rows[1].itemName").value("Mâm cỗ mặn"))
                .andExpect(jsonPath("$.data.rows[1].quantity").value(3.00))
                .andExpect(jsonPath("$.data.rows[1].unit").value("mâm"))
                .andExpect(jsonPath("$.data.rows[1].convertedMonetaryValue").value(1500000.00))
                .andExpect(jsonPath("$.data.rows[1].inKindStatus").value("Consumed"));
    }

    @Test
    @DisplayName("filters are forwarded: eventId, from, to, type, branchId, page, size")
    void list_PassesFilters() throws Exception {
        when(contributionsReportService.getContributionsList("EVT_1", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31), "Cash", "BR_1", 2, 5)).thenReturn(response());

        mockMvc.perform(get(PATH)
                        .param("eventId", "EVT_1")
                        .param("from", "2026-01-01")
                        .param("to", "2026-12-31")
                        .param("type", "Cash")
                        .param("branchId", "BR_1")
                        .param("page", "2")
                        .param("size", "5"))
                .andExpect(status().isOk());

        verify(contributionsReportService).getContributionsList("EVT_1", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31), "Cash", "BR_1", 2, 5);
    }

    @Test
    @DisplayName("size is capped at 200 and negative page is clamped to 0")
    void list_GuardsPagination() throws Exception {
        when(contributionsReportService.getContributionsList(isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(200)))
                .thenReturn(response());

        mockMvc.perform(get(PATH).param("page", "-3").param("size", "5000"))
                .andExpect(status().isOk());

        verify(contributionsReportService).getContributionsList(isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(200));
    }

    @Test
    @DisplayName("a malformed 'from' answers 400 with the field name")
    void list_RejectsMalformedFrom() throws Exception {
        mockMvc.perform(get(PATH).param("from", "01-01-2026"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("from")));
    }

    @Test
    @DisplayName("a malformed 'to' answers 400")
    void list_RejectsMalformedTo() throws Exception {
        mockMvc.perform(get(PATH).param("to", "2026/12/31"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("an unknown contribution type answers 400 through the service")
    void list_RejectsUnknownType() throws Exception {
        when(contributionsReportService.getContributionsList(isNull(), isNull(), isNull(), eq("Barter"), isNull(), anyInt(), anyInt()))
                .thenThrow(new BadRequestException("Loại đóng góp không hợp lệ: 'Barter'. Chỉ chấp nhận: Cash, InKind"));

        mockMvc.perform(get(PATH).param("type", "Barter"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Cash")));
    }

    @Test
    @DisplayName("an event outside the clan answers 404")
    void list_NotFoundForForeignEvent() throws Exception {
        when(contributionsReportService.getContributionsList(eq("EVT_X"), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt()))
                .thenThrow(new ResourceNotFoundException("Event not found with ID: EVT_X"));

        mockMvc.perform(get(PATH).param("eventId", "EVT_X"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("the /api/reports alias also serves the report")
    void list_WorksOnAliasPath() throws Exception {
        when(contributionsReportService.getContributionsList(isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(20)))
                .thenReturn(response());

        mockMvc.perform(get("/api/reports/contributions-list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows").isArray());
    }

    @Test
    @DisplayName("the wrong verb answers 405")
    void list_RejectsWrongVerb() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isMethodNotAllowed());
    }
    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export: sends the file as an attachment with the format's MIME type and no JSON envelope")
    void exportSendsFile() throws Exception {
        byte[] bytes = {0x50, 0x4B, 0x03, 0x04};
        when(contributionsReportService.exportContributionsList(isNull(), isNull(), isNull(), isNull(), isNull(), eq("xlsx")))
                .thenReturn(new ContributionsReportExportFile(bytes, "bao-cao-dong-gop-20261204-1530.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        mockMvc.perform(get(PATH + "/export"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"bao-cao-dong-gop-20261204-1530.xlsx\""))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(bytes));
    }

    @Test
    @DisplayName("export: forwards every filter plus the requested format")
    void exportForwardsFilters() throws Exception {
        when(contributionsReportService.exportContributionsList(eq("EVT_1"), eq(LocalDate.of(2026, 1, 1)),
                eq(LocalDate.of(2026, 12, 31)), eq("InKind"), eq("BR_1"), eq("pdf")))
                .thenReturn(new ContributionsReportExportFile(new byte[]{1}, "f.pdf", "application/pdf"));

        mockMvc.perform(get(PATH + "/export")
                        .param("eventId", "EVT_1")
                        .param("from", "2026-01-01")
                        .param("to", "2026-12-31")
                        .param("type", "InKind")
                        .param("branchId", "BR_1")
                        .param("format", "pdf"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/pdf"));
    }

    @Test
    @DisplayName("export: an unsupported format answers 400, not a binary error page")
    void exportRejectsUnsupportedFormat() throws Exception {
        when(contributionsReportService.exportContributionsList(any(), any(), any(), any(), any(), eq("docx")))
                .thenThrow(new BadRequestException("Định dạng xuất không hợp lệ: 'docx'. Chỉ chấp nhận: xlsx, csv, pdf"));

        mockMvc.perform(get(PATH + "/export").param("format", "docx"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("xlsx, csv, pdf")));
    }

    @Test
    @DisplayName("export: a malformed date is rejected before the service is called")
    void exportRejectsMalformedDate() throws Exception {
        mockMvc.perform(get(PATH + "/export").param("from", "01-01-2026"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("'from'")));
    }
}
