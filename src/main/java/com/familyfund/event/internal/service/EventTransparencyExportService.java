package com.familyfund.event.internal.service;

import com.familyfund.core.export.CellKind;
import com.familyfund.core.export.ExportFile;
import com.familyfund.core.export.ReportCell;
import com.familyfund.core.export.ReportColumn;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.ReportSection;
import com.familyfund.core.export.TabularReportExporter;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse.ActualExpenseItem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Xuất báo cáo minh bạch thu chi sự kiện (US-14) ra Excel/CSV/PDF — nút "tải/in bản báo cáo" của màn hình
 * {@code BaoCaoTaiChinhUI}.
 *
 * <p>Nguồn số liệu là chính {@link EventTransparencyReportResponse} mà endpoint JSON trả về, nên bản in và bản xem trên
 * giao diện không thể lệch nhau. Hai khối: tổng hợp thu chi và chi tiết từng khoản chi đã tất toán.</p>
 */
@Service
@RequiredArgsConstructor
public class EventTransparencyExportService {

    private static final DateTimeFormatter DATE_TIME_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final TabularReportExporter reportExporter;

    public ExportFile export(EventTransparencyReportResponse report, String format) {
        return reportExporter.render(toDocument(report), format);
    }

    private ReportDocument toDocument(EventTransparencyReportResponse report) {
        return new ReportDocument(
                "bao-cao-minh-bach-thu-chi",
                "BÁO CÁO MINH BẠCH THU CHI SỰ KIỆN",
                metaLines(report),
                List.of(summarySection(report), expensesSection(report)));
    }

    private List<String> metaLines(EventTransparencyReportResponse report) {
        List<String> meta = new ArrayList<>();
        meta.add("Dòng họ: " + nullSafe(report.clanId()));
        meta.add("Sự kiện: " + nullSafe(report.eventName())
                + (report.eventId() != null ? " (" + report.eventId() + ")" : ""));
        if (report.eventDatetime() != null) {
            meta.add("Thời gian: " + DATE_TIME_FMT.format(report.eventDatetime()));
        }
        meta.add("Địa điểm: " + (report.location() != null ? report.location() : "—")
                + " • Trạng thái sự kiện: " + (report.eventStatus() != null ? report.eventStatus().name() : "—"));
        if (report.estimatedBudget() != null) {
            meta.add("Ngân sách dự toán: " + moneyText(report.estimatedBudget()) + " đ");
        }
        meta.add("Chế độ: chỉ đọc (readOnly=" + report.readOnly() + ")"
                + (report.isEventClosed() ? " • Sự kiện đã đóng" : ""));
        meta.add("Xuất lúc: " + DATE_TIME_FMT.format(report.generatedAt()));
        return meta;
    }

    private ReportSection summarySection(EventTransparencyReportResponse report) {
        List<ReportColumn> columns = List.of(
                new ReportColumn("Khoản mục", 46f, CellKind.TEXT),
                new ReportColumn("Số tiền / Giá trị (đ)", 20f, CellKind.MONEY),
                new ReportColumn("Ghi chú", 24f, CellKind.TEXT));

        List<List<ReportCell>> rows = List.of(
                row("Tổng thu tiền mặt", money(report.totalCashContribution()), ""),
                row("— Tiền mặt trực tiếp", money(report.cashDirectAmount()), "payment_method = Cash"),
                row("— Chuyển khoản ngân hàng", money(report.bankTransferAmount()), "payment_method = BankTransfer"),
                row("Số lượt đóng góp tiền mặt", number(report.cashContributionCount()), ""),
                row("Tổng quy đổi hiện vật", money(report.totalInKindConvertedValue()),
                        "không gồm hiện vật đã trả lại (Returned)"),
                row("Số lượt đóng góp hiện vật", number(report.inKindContributionCount()), ""),
                row("TỔNG THU", money(report.totalRevenueValue()), "tiền mặt + hiện vật quy đổi"),
                row("Tổng chi thực tế", money(report.totalActualExpense()), "chỉ khoản đã tất toán/hợp lệ"),
                row("Số khoản chi đã tất toán", number(report.actualExpenseCount()), ""),
                row("Chi chờ đối soát / giải trình", money(report.pendingExpenseAmount()), "chưa cộng vào tổng chi"),
                row("Số khoản chờ đối soát", number(report.pendingExpenseCount()), ""),
                row("Thặng dư / thâm hụt tiền mặt", money(report.surplusOrDeficit()),
                        nullSafe(report.balanceStatus())),
                row("Thặng dư / thâm hụt tổng hợp", money(report.totalSurplusOrDeficit()),
                        nullSafe(report.totalBalanceStatus())));

        return new ReportSection("TỔNG HỢP THU CHI", columns, rows, null);
    }

    private ReportSection expensesSection(EventTransparencyReportResponse report) {
        List<ReportColumn> columns = List.of(
                new ReportColumn("STT", 4f, CellKind.NUMBER),
                new ReportColumn("Mã quyết toán", 12f, CellKind.TEXT),
                new ReportColumn("Mã tạm ứng", 12f, CellKind.TEXT),
                new ReportColumn("Hạng mục", 20f, CellKind.TEXT),
                new ReportColumn("Người phụ trách", 16f, CellKind.TEXT),
                new ReportColumn("Tạm ứng (đ)", 11f, CellKind.MONEY),
                new ReportColumn("Thực chi (đ)", 11f, CellKind.MONEY),
                new ReportColumn("Chênh lệch (đ)", 11f, CellKind.MONEY),
                new ReportColumn("Trạng thái", 10f, CellKind.TEXT),
                new ReportColumn("Ngày tất toán", 11f, CellKind.TEXT),
                new ReportColumn("Ghi chú", 18f, CellKind.TEXT));

        List<List<ReportCell>> rows = new ArrayList<>();
        List<ActualExpenseItem> expenses = report.actualExpenses() != null ? report.actualExpenses() : List.of();
        int index = 1;
        BigDecimal advanceTotal = ZERO;
        BigDecimal actualTotal = ZERO;
        BigDecimal differenceTotal = ZERO;
        for (ActualExpenseItem item : expenses) {
            BigDecimal advance = item.advanceAmount() != null ? item.advanceAmount() : ZERO;
            BigDecimal actual = item.actualExpenseAmount() != null ? item.actualExpenseAmount() : ZERO;
            BigDecimal difference = item.differenceAmount() != null ? item.differenceAmount() : ZERO;
            advanceTotal = advanceTotal.add(advance);
            actualTotal = actualTotal.add(actual);
            differenceTotal = differenceTotal.add(difference);
            rows.add(List.of(
                    ReportCell.number(index++),
                    ReportCell.text(item.settlementVoucherId()),
                    ReportCell.text(item.advanceVoucherId()),
                    ReportCell.text(item.taskName()),
                    ReportCell.text(item.recipientMemberName()),
                    ReportCell.money(item.advanceAmount()),
                    ReportCell.money(item.actualExpenseAmount()),
                    ReportCell.money(item.differenceAmount()),
                    ReportCell.text(item.status()),
                    ReportCell.text(item.settledAt() != null ? DATE_FMT.format(item.settledAt()) : ""),
                    ReportCell.text(item.expenseNotes())));
        }

        List<ReportCell> totals = List.of(
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.text("TỔNG CỘNG"),
                ReportCell.text(expenses.size() + " khoản"),
                ReportCell.money(advanceTotal),
                ReportCell.money(actualTotal),
                ReportCell.money(differenceTotal),
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.empty());

        return new ReportSection("CHI TIẾT CÁC KHOẢN CHI ĐÃ TẤT TOÁN", columns, rows, totals);
    }

    private List<ReportCell> row(String label, ReportCell value, String note) {
        return List.of(ReportCell.text(label), value, ReportCell.text(note));
    }

    private ReportCell money(BigDecimal value) {
        return ReportCell.money(value != null ? value : ZERO);
    }

    private ReportCell number(Number value) {
        return ReportCell.number(value != null ? value : 0);
    }

    private String moneyText(BigDecimal value) {
        return new java.text.DecimalFormat("#,##0").format(value != null ? value : ZERO);
    }

    private String nullSafe(Object value) {
        return value != null ? String.valueOf(value) : "—";
    }
}