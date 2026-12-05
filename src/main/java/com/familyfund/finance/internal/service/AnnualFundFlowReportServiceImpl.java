package com.familyfund.finance.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.export.CellKind;
import com.familyfund.core.export.ExportFile;
import com.familyfund.core.export.ReportCell;
import com.familyfund.core.export.ReportColumn;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.ReportSection;
import com.familyfund.core.export.TabularReportExporter;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowReportResponse;
import com.familyfund.finance.internal.dto.response.AnnualFundFlowYear;
import com.familyfund.finance.internal.dto.response.MonthlyFundBalancePoint;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository.AnnualClosingBalanceProjection;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository.AnnualFundFlowProjection;
import com.familyfund.finance.internal.repository.AnnualFundFlowReportRepository.MonthlyBalanceProjection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Báo cáo dòng tiền quỹ theo năm (US-71) — màn hình "Báo cáo Sức khỏe Tài chính Dòng họ": bảng cân đối nhiều năm và
 * đường biến động số dư Quỹ chung, khớp với Sổ cái.
 *
 * <p>Hai truy vấn native trên {@code immutable_ledgers}: một gom theo năm (thu, chi, thặng dư kết chuyển, chi việc lớn,
 * số sự kiện, đã khoá sổ) và một gom theo tháng (điểm trên biểu đồ đường). Số dư cuối kỳ lấy từ {@code running_balance}
 * của bút toán mới nhất — tức là con số đã được bảo vệ bằng chuỗi băm, không phải phép cộng suy ra — và mỗi năm có cờ
 * {@code consistent} để tự kiểm tra {@code đầu kỳ + thu - chi == cuối kỳ}.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AnnualFundFlowReportServiceImpl implements AnnualFundFlowReportService {

    private static final int MIN_YEAR = 1900;
    private static final int MAX_YEAR = 2100;
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private static final ZoneId CLAN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(CLAN_ZONE);

    private final AnnualFundFlowReportRepository annualFundFlowReportRepository;
    private final TabularReportExporter reportExporter;

    @Override
    public AnnualFundFlowReportResponse getAnnualFundFlow(Integer fromYear, Integer toYear) {
        int normalizedFrom = validateYear(fromYear, "fromYear", MIN_YEAR);
        int normalizedTo = validateYear(toYear, "toYear", MAX_YEAR);
        if (normalizedFrom > normalizedTo) {
            throw new BadRequestException("'fromYear' phải nhỏ hơn hoặc bằng 'toYear'");
        }

        String clanId = TenantContext.getClanId();
        List<AnnualFundFlowProjection> aggregates = annualFundFlowReportRepository.aggregateByYear(clanId);
        Map<Integer, BigDecimal> closingByYear = new LinkedHashMap<>();
        for (AnnualClosingBalanceProjection closing : annualFundFlowReportRepository.findClosingBalancesByYear(clanId)) {
            if (closing.getYear() != null) {
                closingByYear.put(closing.getYear(), amount(closing.getClosingBalance()));
            }
        }

        List<AnnualFundFlowYear> allYears = buildYears(aggregates, closingByYear);
        List<AnnualFundFlowYear> filtered = allYears.stream()
                .filter(year -> year.year() >= normalizedFrom && year.year() <= normalizedTo)
                .toList();

        List<MonthlyFundBalancePoint> trend = annualFundFlowReportRepository.findMonthlyBalances(clanId).stream()
                .filter(month -> month.getYear() != null && month.getYear() >= normalizedFrom && month.getYear() <= normalizedTo)
                .map(this::toPoint)
                .toList();

        return new AnnualFundFlowReportResponse(
                Instant.now(),
                new AnnualFundFlowReportResponse.ReportFilters(
                        fromYear != null ? fromYear : null,
                        toYear != null ? toYear : null),
                summarize(filtered),
                filtered,
                trend);
    }

    @Override
    public ExportFile exportAnnualFundFlow(Integer fromYear, Integer toYear, String format) {
        return reportExporter.render(toDocument(getAnnualFundFlow(fromYear, toYear)), format);
    }

    // ------------------------------------------------------------------ aggregation

    /**
     * Ghép số dư đầu kỳ của từng năm từ số dư cuối kỳ của năm liền trước. Tính trên **toàn bộ** lịch sử rồi mới lọc, để
     * khi người dùng chọn {@code fromYear=2026} thì số dư đầu kỳ 2026 vẫn là số dư cuối kỳ 2025 chứ không phải 0.
     */
    private List<AnnualFundFlowYear> buildYears(List<AnnualFundFlowProjection> aggregates,
                                                Map<Integer, BigDecimal> closingByYear) {
        List<AnnualFundFlowYear> years = new ArrayList<>();
        BigDecimal opening = ZERO;
        for (AnnualFundFlowProjection aggregate : aggregates) {
            int year = aggregate.getYear() != null ? aggregate.getYear() : 0;
            BigDecimal totalIncome = amount(aggregate.getTotalIncome());
            BigDecimal totalExpense = amount(aggregate.getTotalExpense());
            BigDecimal closing = closingByYear.getOrDefault(year, opening.add(totalIncome).subtract(totalExpense));
            boolean consistent = opening.add(totalIncome).subtract(totalExpense)
                    .setScale(2, RoundingMode.HALF_UP)
                    .compareTo(closing.setScale(2, RoundingMode.HALF_UP)) == 0;

            years.add(new AnnualFundFlowYear(
                    year,
                    opening.setScale(2, RoundingMode.HALF_UP),
                    amount(aggregate.getEventSurplusTotal()).setScale(2, RoundingMode.HALF_UP),
                    amount(aggregate.getAdjustmentTotal()).setScale(2, RoundingMode.HALF_UP),
                    amount(aggregate.getCommonFundExpense()).setScale(2, RoundingMode.HALF_UP),
                    totalIncome.setScale(2, RoundingMode.HALF_UP),
                    totalExpense.setScale(2, RoundingMode.HALF_UP),
                    closing.setScale(2, RoundingMode.HALF_UP),
                    aggregate.getEventCount() != null ? aggregate.getEventCount() : 0,
                    aggregate.getEntryCount() != null ? aggregate.getEntryCount() : 0,
                    Boolean.TRUE.equals(aggregate.getSealed()),
                    consistent));
            opening = closing;
        }
        return years;
    }

    private AnnualFundFlowReportResponse.ReportSummary summarize(List<AnnualFundFlowYear> years) {
        if (years.isEmpty()) {
            return new AnnualFundFlowReportResponse.ReportSummary(
                    0, ZERO, ZERO, ZERO, ZERO, ZERO, ZERO, true);
        }
        BigDecimal totalIncome = ZERO;
        BigDecimal totalExpense = ZERO;
        BigDecimal eventSurplus = ZERO;
        BigDecimal commonFundExpense = ZERO;
        boolean consistent = true;
        for (AnnualFundFlowYear year : years) {
            totalIncome = totalIncome.add(year.totalIncome());
            totalExpense = totalExpense.add(year.totalExpense());
            eventSurplus = eventSurplus.add(year.eventSurplusTotal());
            commonFundExpense = commonFundExpense.add(year.commonFundExpense());
            consistent &= year.consistent();
        }
        AnnualFundFlowYear first = years.getFirst();
        AnnualFundFlowYear last = years.getLast();
        return new AnnualFundFlowReportResponse.ReportSummary(
                years.size(),
                first.openingBalance(),
                totalIncome.setScale(2, RoundingMode.HALF_UP),
                totalExpense.setScale(2, RoundingMode.HALF_UP),
                eventSurplus.setScale(2, RoundingMode.HALF_UP),
                commonFundExpense.setScale(2, RoundingMode.HALF_UP),
                last.closingBalance(),
                consistent);
    }

    private MonthlyFundBalancePoint toPoint(MonthlyBalanceProjection projection) {
        return new MonthlyFundBalancePoint(
                projection.getPeriod(),
                projection.getYear() != null ? projection.getYear() : 0,
                projection.getMonth() != null ? projection.getMonth() : 0,
                amount(projection.getIncome()).setScale(2, RoundingMode.HALF_UP),
                amount(projection.getExpense()).setScale(2, RoundingMode.HALF_UP),
                amount(projection.getClosingBalance()).setScale(2, RoundingMode.HALF_UP));
    }

    // ------------------------------------------------------------------ export

    private ReportDocument toDocument(AnnualFundFlowReportResponse report) {
        List<ReportColumn> yearColumns = List.of(
                new ReportColumn("Năm", 7f, CellKind.NUMBER),
                new ReportColumn("Số dư đầu kỳ", 13f, CellKind.MONEY),
                new ReportColumn("Thặng dư kết chuyển", 14f, CellKind.MONEY),
                new ReportColumn("Bù trừ điều chỉnh", 13f, CellKind.MONEY),
                new ReportColumn("Tổng thu quỹ", 12f, CellKind.MONEY),
                new ReportColumn("Chi việc lớn", 12f, CellKind.MONEY),
                new ReportColumn("Tổng chi", 12f, CellKind.MONEY),
                new ReportColumn("Số dư cuối kỳ", 13f, CellKind.MONEY),
                new ReportColumn("Số sự kiện", 8f, CellKind.NUMBER),
                new ReportColumn("Bút toán", 7f, CellKind.NUMBER),
                new ReportColumn("Khớp sổ", 9f, CellKind.TEXT));

        List<List<ReportCell>> yearRows = new ArrayList<>();
        for (AnnualFundFlowYear year : report.years()) {
            yearRows.add(List.of(
                    ReportCell.number(year.year()),
                    ReportCell.money(year.openingBalance()),
                    ReportCell.money(year.eventSurplusTotal()),
                    ReportCell.money(year.adjustmentTotal()),
                    ReportCell.money(year.totalIncome()),
                    ReportCell.money(year.commonFundExpense()),
                    ReportCell.money(year.totalExpense()),
                    ReportCell.money(year.closingBalance()),
                    ReportCell.number(year.eventCount()),
                    ReportCell.number(year.entryCount()),
                    ReportCell.text(year.consistent() ? "Có" : "KHÔNG")));
        }

        AnnualFundFlowReportResponse.ReportSummary summary = report.summary();
        List<ReportCell> yearTotals = List.of(
                ReportCell.empty(),
                ReportCell.money(summary.openingBalance()),
                ReportCell.money(summary.eventSurplusTotal()),
                ReportCell.empty(),
                ReportCell.money(summary.totalIncome()),
                ReportCell.money(summary.commonFundExpense()),
                ReportCell.money(summary.totalExpense()),
                ReportCell.money(summary.closingBalance()),
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.text(summary.consistent() ? "Có" : "KHÔNG"));

        List<ReportColumn> trendColumns = List.of(
                new ReportColumn("Kỳ", 9f, CellKind.TEXT),
                new ReportColumn("Thu trong tháng", 14f, CellKind.MONEY),
                new ReportColumn("Chi trong tháng", 14f, CellKind.MONEY),
                new ReportColumn("Số dư cuối tháng", 15f, CellKind.MONEY));
        List<List<ReportCell>> trendRows = new ArrayList<>();
        for (MonthlyFundBalancePoint point : report.balanceTrend()) {
            trendRows.add(List.of(
                    ReportCell.text(point.period()),
                    ReportCell.money(point.income()),
                    ReportCell.money(point.expense()),
                    ReportCell.money(point.closingBalance())));
        }

        List<String> meta = new ArrayList<>();
        meta.add("Dòng họ: " + TenantContext.getClanId());
        meta.add("Khoảng năm: " + (report.filters().fromYear() != null ? report.filters().fromYear() : "đầu tiên")
                + " → " + (report.filters().toYear() != null ? report.filters().toYear() : "hiện tại"));
        meta.add("Xuất lúc: " + DATE_TIME_FMT.format(report.generatedAt()));
        meta.add(String.format("Số năm: %d • Tổng thu: %s đ • Tổng chi: %s đ • Số dư cuối: %s đ",
                summary.yearCount(), moneyText(summary.totalIncome()), moneyText(summary.totalExpense()),
                moneyText(summary.closingBalance())));

        return new ReportDocument(
                "bao-cao-dong-tien-quy-theo-nam",
                "BÁO CÁO SỨC KHỎE TÀI CHÍNH DÒNG HỌ — DÒNG TIỀN QUỸ THEO NĂM",
                meta,
                List.of(
                        new ReportSection("BẢNG CÂN ĐỐI TÀI CHÍNH NHIỀU NĂM", yearColumns, yearRows, yearTotals),
                        new ReportSection("BIẾN ĐỘNG SỐ DƯ QUỸ CHUNG THEO THÁNG", trendColumns, trendRows, null)));
    }

    private String moneyText(BigDecimal value) {
        return new java.text.DecimalFormat("#,##0").format(value != null ? value : ZERO);
    }

    // ------------------------------------------------------------------ helpers

    private int validateYear(Integer year, String parameter, int fallback) {
        if (year == null) {
            return fallback;
        }
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new BadRequestException("Tham số '" + parameter + "' phải nằm trong khoảng "
                    + MIN_YEAR + ".." + MAX_YEAR + ", nhận được: " + year);
        }
        return year;
    }

    private static BigDecimal amount(BigDecimal value) {
        return value != null ? value : ZERO;
    }
}