package com.familyfund.finance.internal.controller;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.export.ExportFile;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowReportResponse;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowYear;
import com.familyfund.finance.internal.dto.response.MonthlyFundBalancePoint;
import com.familyfund.finance.internal.service.AnnualFundFlowReportService;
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
 * Web-layer tests of {@link AnnualFundFlowReportController} (US-71): the JSON contract of the multi-year balance sheet and
 * the balance chart, the year parameters and the file export headers.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class AnnualFundFlowReportControllerTest {

    private static final String PATH = "/api/v1/reports/annual-fund-flow";

    private MockMvc mockMvc;

    @Mock
    private AnnualFundFlowReportService annualFundFlowReportService;

    @InjectMocks
    private AnnualFundFlowReportController controller;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private AnnualFundFlowReportResponse response() {
        AnnualFundFlowYear y2025 = new AnnualFundFlowYear(2025, new BigDecimal("0.00"), new BigDecimal("5000000.00"),
                new BigDecimal("0.00"), new BigDecimal("2000000.00"), new BigDecimal("5000000.00"),
                new BigDecimal("2000000.00"), new BigDecimal("3000000.00"), 1, 3, false, true);
        AnnualFundFlowYear y2026 = new AnnualFundFlowYear(2026, new BigDecimal("3000000.00"),
                new BigDecimal("4000000.00"), new BigDecimal("-500000.00"), new BigDecimal("1500000.00"),
                new BigDecimal("4000000.00"), new BigDecimal("2000000.00"), new BigDecimal("5000000.00"),
                1, 4, true, true);
        return new AnnualFundFlowReportResponse(
                Instant.parse("2026-12-05T03:00:00Z"),
                new AnnualFundFlowReportResponse.ReportFilters(null, null),
                new AnnualFundFlowReportResponse.ReportSummary(2, new BigDecimal("0.00"),
                        new BigDecimal("9000000.00"), new BigDecimal("4000000.00"), new BigDecimal("9000000.00"),
                        new BigDecimal("3500000.00"), new BigDecimal("5000000.00"), true),
                List.of(y2025, y2026),
                List.of(new MonthlyFundBalancePoint("2026-03", 2026, 3, new BigDecimal("4000000.00"),
                        new BigDecimal("0.00"), new BigDecimal("7000000.00"))));
    }

    @Test
    @DisplayName("200: the yearly balance sheet, the trend and the summary are serialised as documented")
    void returnsReport() throws Exception {
        when(annualFundFlowReportService.getAnnualFundFlow(isNull(), isNull())).thenReturn(response());

        mockMvc.perform(get(PATH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.summary.yearCount").value(2))
                .andExpect(jsonPath("$.data.summary.totalIncome").value(9000000.00))
                .andExpect(jsonPath("$.data.summary.closingBalance").value(5000000.00))
                .andExpect(jsonPath("$.data.summary.consistent").value(true))
                .andExpect(jsonPath("$.data.years.length()").value(2))
                .andExpect(jsonPath("$.data.years[0].year").value(2025))
                .andExpect(jsonPath("$.data.years[1].openingBalance").value(3000000.00))
                .andExpect(jsonPath("$.data.years[1].commonFundExpense").value(1500000.00))
                .andExpect(jsonPath("$.data.years[1].sealed").value(true))
                .andExpect(jsonPath("$.data.balanceTrend.length()").value(1))
                .andExpect(jsonPath("$.data.balanceTrend[0].period").value("2026-03"))
                .andExpect(jsonPath("$.data.balanceTrend[0].closingBalance").value(7000000.00));
    }

    @Test
    @DisplayName("fromYear and toYear are parsed and forwarded")
    void forwardsYears() throws Exception {
        when(annualFundFlowReportService.getAnnualFundFlow(eq(2025), eq(2026))).thenReturn(response());

        mockMvc.perform(get(PATH).param("fromYear", "2025").param("toYear", "2026"))
                .andExpect(status().isOk());

        verify(annualFundFlowReportService).getAnnualFundFlow(2025, 2026);
    }

    @Test
    @DisplayName("400: a non-numeric year names the parameter instead of failing with a 500")
    void rejectsMalformedYear() throws Exception {
        mockMvc.perform(get(PATH).param("fromYear", "hai-nghin"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("'fromYear'")));

        mockMvc.perform(get(PATH).param("toYear", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("'toYear'")));
    }

    @Test
    @DisplayName("400: an inverted range coming from the service keeps the standard envelope")
    void propagatesRangeError() throws Exception {
        when(annualFundFlowReportService.getAnnualFundFlow(eq(2026), eq(2025)))
                .thenThrow(new BadRequestException("'fromYear' phải nhỏ hơn hoặc bằng 'toYear'"));

        mockMvc.perform(get(PATH).param("fromYear", "2026").param("toYear", "2025"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("fromYear")));
    }

    @Test
    @DisplayName("export: serves the file as an attachment with the requested MIME type")
    void exportsFile() throws Exception {
        byte[] bytes = {0x50, 0x4B, 0x03, 0x04};
        when(annualFundFlowReportService.exportAnnualFundFlow(isNull(), isNull(), eq("xlsx")))
                .thenReturn(new ExportFile(bytes, "bao-cao-dong-tien-quy-theo-nam-20261205-1200.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        mockMvc.perform(get(PATH + "/export"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"bao-cao-dong-tien-quy-theo-nam-20261205-1200.xlsx\""))
                .andExpect(content().bytes(bytes));
    }

    @Test
    @DisplayName("405: the report is read-only")
    void rejectsPost() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isMethodNotAllowed());
    }
}