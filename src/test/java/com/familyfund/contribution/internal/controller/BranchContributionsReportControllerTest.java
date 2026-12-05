package com.familyfund.contribution.internal.controller;

import com.familyfund.contribution.internal.dto.response.BranchContributionReportRow;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportResponse;
import com.familyfund.contribution.internal.dto.response.BranchContributionsReportSummary;
import com.familyfund.contribution.internal.service.BranchContributionsReportService;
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
import java.util.List;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web-layer tests of {@link BranchContributionsReportController} (US-69): the JSON contract, the {@code maSuKien}/{@code year}
 * parameters and the 400/404 branches.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class BranchContributionsReportControllerTest {

    private static final String PATH = "/api/v1/reports/branch-contributions";

    private MockMvc mockMvc;

    @Mock
    private BranchContributionsReportService branchContributionsReportService;

    @InjectMocks
    private BranchContributionsReportController controller;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private BranchContributionsReportResponse response() {
        BranchContributionReportRow root = new BranchContributionReportRow(
                "BR_ROOT", "Chi Trưởng", null, 1, 0, false, 1, 3, 2, 2,
                new BigDecimal("600000.00"), new BigDecimal("400000.00"), new BigDecimal("1000000.00"),
                new BigDecimal("5000000.00"), new BigDecimal("0.00"), new BigDecimal("5000000.00"),
                new BigDecimal("5600000.00"), new BigDecimal("400000.00"), new BigDecimal("6000000.00"),
                new BigDecimal("100.00"), 1);
        BranchContributionReportRow child = new BranchContributionReportRow(
                "BR_A", "Chi Hai", "BR_ROOT", 2, 1, true, 0, 1, 1, 1,
                new BigDecimal("2000000.00"), new BigDecimal("0.00"), new BigDecimal("2000000.00"),
                new BigDecimal("0.00"), new BigDecimal("3000000.00"), new BigDecimal("3000000.00"),
                new BigDecimal("2000000.00"), new BigDecimal("3000000.00"), new BigDecimal("5000000.00"),
                new BigDecimal("83.33"), 2);
        BranchContributionsReportSummary summary = new BranchContributionsReportSummary(
                2, 2, new BigDecimal("2600000.00"), new BigDecimal("3400000.00"), new BigDecimal("6000000.00"),
                new BigDecimal("3000000.00"), "BR_ROOT", "Chi Trưởng", new BigDecimal("6000000.00"));
        return new BranchContributionsReportResponse(
                Instant.parse("2026-03-12T03:00:00Z"),
                new BranchContributionsReportResponse.ReportFilters(null, null, null, null, false),
                summary,
                List.of(root, child));
    }

    @Test
    @DisplayName("200: the branch rows, the summary and the echoed filters are serialised as documented")
    void returnsReport() throws Exception {
        when(branchContributionsReportService.getBranchContributions(isNull(), isNull(), isNull()))
                .thenReturn(response());

        mockMvc.perform(get(PATH))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.branches.length()").value(2))
                .andExpect(jsonPath("$.data.branches[0].branchId").value("BR_ROOT"))
                .andExpect(jsonPath("$.data.branches[0].recursiveTotalAmount").value(6000000.00))
                .andExpect(jsonPath("$.data.branches[0].sharePercent").value(100.00))
                .andExpect(jsonPath("$.data.branches[0].rank").value(1))
                .andExpect(jsonPath("$.data.branches[1].parentBranchId").value("BR_ROOT"))
                .andExpect(jsonPath("$.data.branches[1].depth").value(1))
                .andExpect(jsonPath("$.data.summary.clanTotalAmount").value(6000000.00))
                .andExpect(jsonPath("$.data.summary.topBranchId").value("BR_ROOT"))
                .andExpect(jsonPath("$.data.filters.scopedToOwner").value(false));
    }

    @Test
    @DisplayName("the Vietnamese alias maSuKien is accepted for eventId")
    void acceptsMaSuKienAlias() throws Exception {
        when(branchContributionsReportService.getBranchContributions(eq("EVT_1"), isNull(), isNull()))
                .thenReturn(response());

        mockMvc.perform(get(PATH).param("maSuKien", "EVT_1"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("eventId wins when both spellings are sent")
    void prefersEventIdOverAlias() throws Exception {
        when(branchContributionsReportService.getBranchContributions(eq("EVT_PRIMARY"), isNull(), isNull()))
                .thenReturn(response());

        mockMvc.perform(get(PATH).param("eventId", "EVT_PRIMARY").param("maSuKien", "EVT_IGNORED"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("year and branchId are parsed and forwarded")
    void forwardsFilters() throws Exception {
        when(branchContributionsReportService.getBranchContributions(isNull(), eq(2026), eq("BR_A")))
                .thenReturn(response());

        mockMvc.perform(get(PATH).param("year", "2026").param("branchId", "BR_A"))
                .andExpect(status().isOk());

        verify(branchContributionsReportService).getBranchContributions(isNull(), eq(2026), eq("BR_A"));
    }

    @Test
    @DisplayName("400: a non-numeric year names the parameter instead of failing with a 500")
    void rejectsMalformedYear() throws Exception {
        mockMvc.perform(get(PATH).param("year", "hai-nghin"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("'year'")));
    }

    @Test
    @DisplayName("404: an unknown branch id")
    void propagatesNotFound() throws Exception {
        when(branchContributionsReportService.getBranchContributions(anyStringOrNull(), anyYearOrNull(), eq("BR_NOPE")))
                .thenThrow(new ResourceNotFoundException("Branch not found with ID: BR_NOPE"));

        mockMvc.perform(get(PATH).param("branchId", "BR_NOPE"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("400: an out-of-range year coming from the service keeps the standard error envelope")
    void propagatesBadRequest() throws Exception {
        when(branchContributionsReportService.getBranchContributions(anyStringOrNull(), eq(1800), anyStringOrNull()))
                .thenThrow(new BadRequestException("Tham số 'year' phải nằm trong khoảng 1900..2100"));

        mockMvc.perform(get(PATH).param("year", "1800"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("1900")));
    }

    @Test
    @DisplayName("export: sends the file as an attachment with the format's MIME type")
    void exportsFile() throws Exception {
        byte[] bytes = {0x50, 0x4B, 0x03, 0x04};
        when(branchContributionsReportService.exportBranchContributions(isNull(), isNull(), isNull(), eq("xlsx")))
                .thenReturn(new com.familyfund.core.export.ExportFile(bytes,
                        "bao-cao-dong-gop-theo-nhanh-20261205-0110.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        mockMvc.perform(get(PATH + "/export"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string(
                        "Content-Disposition",
                        "attachment; filename=\"bao-cao-dong-gop-theo-nhanh-20261205-0110.xlsx\""))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(bytes));
    }

    @Test
    @DisplayName("export: forwards the filters and the requested format")
    void exportForwardsFilters() throws Exception {
        when(branchContributionsReportService.exportBranchContributions(eq("EVT_1"), eq(2026), eq("BR_A"), eq("pdf")))
                .thenReturn(new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.pdf", "application/pdf"));

        mockMvc.perform(get(PATH + "/export")
                        .param("eventId", "EVT_1")
                        .param("year", "2026")
                        .param("branchId", "BR_A")
                        .param("format", "pdf"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentType("application/pdf"));
    }

    @Test
    @DisplayName("export: a malformed year is rejected before the service is called")
    void exportRejectsMalformedYear() throws Exception {
        mockMvc.perform(get(PATH + "/export").param("year", "abc"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("405: the report is read-only")
    void rejectsPost() throws Exception {
        mockMvc.perform(post(PATH))
                .andExpect(status().isMethodNotAllowed());
    }

    private static String anyStringOrNull() {
        return org.mockito.ArgumentMatchers.nullable(String.class);
    }

    private static Integer anyYearOrNull() {
        return org.mockito.ArgumentMatchers.nullable(Integer.class);
    }
}
