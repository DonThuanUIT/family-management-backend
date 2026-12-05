package com.familyfund.finance.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.TabularReportExporter;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowReportResponse;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowYear;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository.AnnualClosingBalanceProjection;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository.AnnualFundFlowProjection;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository.MonthlyBalanceProjection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests of {@link AnnualFundFlowReportServiceImpl} (US-71): ghép số dư đầu kỳ từ năm trước, tổng hợp nhiều năm,
 * cờ khớp sổ cái, chuỗi tháng cho biểu đồ đường và các guard rail của tham số năm.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class AnnualFundFlowReportServiceImplTest {

    private static final String CLAN = "CLAN_71";

    @Mock
    private AnnualFundFlowReportRepository annualFundFlowReportRepository;
    @Mock
    private TabularReportExporter reportExporter;

    @InjectMocks
    private AnnualFundFlowReportServiceImpl service;

    @BeforeEach
    void setUp() {
        TenantContext.setClanId(CLAN);
        lenient().when(annualFundFlowReportRepository.aggregateByYear(CLAN)).thenReturn(List.of(
                aggregate(2025, "5000000", "2000000", "5000000", "2000000", "0", 3, 1, false),
                aggregate(2026, "4000000", "2000000", "4000000", "1500000", "-500000", 5, 1, true)));
        lenient().when(annualFundFlowReportRepository.findClosingBalancesByYear(CLAN)).thenReturn(List.of(
                closing(2025, "3000000"),
                closing(2026, "5000000")));
        lenient().when(annualFundFlowReportRepository.findMonthlyBalances(CLAN)).thenReturn(List.of(
                month("2025-06", 2025, 6, "5000000", "0", "5000000"),
                month("2025-12", 2025, 12, "0", "2000000", "3000000"),
                month("2026-01", 2026, 1, "0", "0", "3000000"),
                month("2026-03", 2026, 3, "4000000", "0", "7000000"),
                month("2026-09", 2026, 9, "0", "2000000", "5000000")));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private AnnualFundFlowProjection aggregate(int year, String income, String expense, String surplus,
                                               String commonFund, String adjustment, int entries, int events,
                                               boolean sealed) {
        return new AnnualFundFlowProjection() {
            public Integer getYear() { return year; }
            public BigDecimal getTotalIncome() { return new BigDecimal(income); }
            public BigDecimal getTotalExpense() { return new BigDecimal(expense); }
            public BigDecimal getEventSurplusTotal() { return new BigDecimal(surplus); }
            public BigDecimal getCommonFundExpense() { return new BigDecimal(commonFund); }
            public BigDecimal getAdjustmentTotal() { return new BigDecimal(adjustment); }
            public Integer getEntryCount() { return entries; }
            public Integer getEventCount() { return events; }
            public Boolean getSealed() { return sealed; }
        };
    }

    private AnnualClosingBalanceProjection closing(int year, String balance) {
        return new AnnualClosingBalanceProjection() {
            public Integer getYear() { return year; }
            public BigDecimal getClosingBalance() { return new BigDecimal(balance); }
        };
    }

    private MonthlyBalanceProjection month(String period, int year, int month, String income, String expense,
                                           String closing) {
        return new MonthlyBalanceProjection() {
            public String getPeriod() { return period; }
            public Integer getYear() { return year; }
            public Integer getMonth() { return month; }
            public BigDecimal getIncome() { return new BigDecimal(income); }
            public BigDecimal getExpense() { return new BigDecimal(expense); }
            public BigDecimal getClosingBalance() { return new BigDecimal(closing); }
        };
    }

    // ------------------------------------------------------------------ yearly balance sheet

    @Test
    @DisplayName("each year carries the previous year's closing balance as its opening balance")
    void chainsOpeningBalances() {
        AnnualFundFlowReportResponse response = service.getAnnualFundFlow(null, null);

        assertThat(response.years()).hasSize(2);
        AnnualFundFlowYear first = response.years().get(0);
        AnnualFundFlowYear second = response.years().get(1);
        assertThat(first.year()).isEqualTo(2025);
        assertThat(first.openingBalance()).isEqualByComparingTo("0");
        assertThat(first.closingBalance()).isEqualByComparingTo("3000000");
        assertThat(second.openingBalance()).isEqualByComparingTo("3000000");
        assertThat(second.closingBalance()).isEqualByComparingTo("5000000");
        assertThat(second.eventSurplusTotal()).isEqualByComparingTo("4000000");
        assertThat(second.commonFundExpense()).isEqualByComparingTo("1500000");
        assertThat(second.adjustmentTotal()).isEqualByComparingTo("-500000");
        assertThat(second.sealed()).isTrue();
        assertThat(first.sealed()).isFalse();
    }

    @Test
    @DisplayName("selecting a later fromYear keeps the real opening balance of that year")
    void keepsOpeningBalanceWhenFiltering() {
        AnnualFundFlowReportResponse response = service.getAnnualFundFlow(2026, null);

        assertThat(response.years()).hasSize(1);
        assertThat(response.years().getFirst().openingBalance()).isEqualByComparingTo("3000000");
        assertThat(response.years().getFirst().closingBalance()).isEqualByComparingTo("5000000");
    }

    @Test
    @DisplayName("the summary aggregates the selected range and keeps the first opening / last closing")
    void summarizesRange() {
        var summary = service.getAnnualFundFlow(null, null).summary();

        assertThat(summary.yearCount()).isEqualTo(2);
        assertThat(summary.openingBalance()).isEqualByComparingTo("0");
        assertThat(summary.totalIncome()).isEqualByComparingTo("9000000");
        assertThat(summary.totalExpense()).isEqualByComparingTo("4000000");
        assertThat(summary.eventSurplusTotal()).isEqualByComparingTo("9000000");
        assertThat(summary.commonFundExpense()).isEqualByComparingTo("3500000");
        assertThat(summary.closingBalance()).isEqualByComparingTo("5000000");
        assertThat(summary.consistent()).isTrue();
    }

    @Test
    @DisplayName("a year whose closing balance does not match the arithmetic is flagged, not hidden")
    void flagsInconsistentYear() {
        when(annualFundFlowReportRepository.findClosingBalancesByYear(CLAN)).thenReturn(List.of(
                closing(2025, "3000000"),
                closing(2026, "9999999")));

        AnnualFundFlowReportResponse response = service.getAnnualFundFlow(null, null);

        assertThat(response.years().get(1).consistent()).isFalse();
        assertThat(response.summary().consistent()).isFalse();
        assertThat(response.years().get(1).closingBalance()).isEqualByComparingTo("9999999");
    }

    // ------------------------------------------------------------------ trend

    @Test
    @DisplayName("the monthly series feeds the balance chart and ends at the last closing balance")
    void exposesMonthlyTrend() {
        AnnualFundFlowReportResponse response = service.getAnnualFundFlow(null, null);

        assertThat(response.balanceTrend()).hasSize(5);
        assertThat(response.balanceTrend().getFirst().period()).isEqualTo("2025-06");
        assertThat(response.balanceTrend().getLast().closingBalance()).isEqualByComparingTo("5000000");
        assertThat(response.balanceTrend().getLast().closingBalance())
                .isEqualByComparingTo(response.years().getLast().closingBalance());
        assertThat(response.balanceTrend().get(3).income()).isEqualByComparingTo("4000000");
    }

    @Test
    @DisplayName("the trend is filtered by the same year range as the balance sheet")
    void filtersTrend() {
        AnnualFundFlowReportResponse response = service.getAnnualFundFlow(2026, 2026);

        assertThat(response.balanceTrend()).hasSize(3);
        assertThat(response.balanceTrend()).allSatisfy(p -> assertThat(p.year()).isEqualTo(2026));
        assertThat(response.years()).hasSize(1);
    }

    // ------------------------------------------------------------------ guard rails

    @Test
    @DisplayName("fromYear must not be after toYear")
    void rejectsInvertedRange() {
        assertThatThrownBy(() -> service.getAnnualFundFlow(2026, 2025))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("fromYear");
    }

    @Test
    @DisplayName("years outside 1900..2100 are rejected")
    void validatesYearBounds() {
        assertThatThrownBy(() -> service.getAnnualFundFlow(1800, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("fromYear");
        assertThatThrownBy(() -> service.getAnnualFundFlow(null, 3000))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("toYear");
    }

    @Test
    @DisplayName("an empty ledger answers an empty but well-formed report")
    void handlesEmptyLedger() {
        when(annualFundFlowReportRepository.aggregateByYear(CLAN)).thenReturn(List.of());
        when(annualFundFlowReportRepository.findClosingBalancesByYear(CLAN)).thenReturn(List.of());
        when(annualFundFlowReportRepository.findMonthlyBalances(CLAN)).thenReturn(List.of());

        AnnualFundFlowReportResponse response = service.getAnnualFundFlow(null, null);

        assertThat(response.years()).isEmpty();
        assertThat(response.balanceTrend()).isEmpty();
        assertThat(response.summary().yearCount()).isZero();
        assertThat(response.summary().closingBalance()).isEqualByComparingTo("0");
        assertThat(response.summary().consistent()).isTrue();
    }

    // ------------------------------------------------------------------ export

    @Test
    @DisplayName("export renders the multi-year sheet and the monthly trend")
    void exportsReport() {
        when(reportExporter.render(any(), eq("pdf"))).thenReturn(
                new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.pdf", "application/pdf"));

        service.exportAnnualFundFlow(null, null, "pdf");

        ArgumentCaptor<ReportDocument> captor = ArgumentCaptor.forClass(ReportDocument.class);
        verify(reportExporter).render(captor.capture(), eq("pdf"));
        ReportDocument document = captor.getValue();
        assertThat(document.fileBaseName()).isEqualTo("bao-cao-dong-tien-quy-theo-nam");
        assertThat(document.sections()).hasSize(2);
        assertThat(document.sections().get(0).rows()).hasSize(2);
        assertThat(document.sections().get(1).rows()).hasSize(5);
        assertThat(document.sections().get(0).totalsRow()).isNotEmpty();
    }
}