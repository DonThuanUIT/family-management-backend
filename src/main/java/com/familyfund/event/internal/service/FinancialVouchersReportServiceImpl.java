package com.familyfund.event.internal.service;

import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.export.CellKind;
import com.familyfund.core.export.ExportFile;
import com.familyfund.core.export.ReportCell;
import com.familyfund.core.export.ReportColumn;
import com.familyfund.core.export.ReportDocument;
import com.familyfund.core.export.ReportSection;
import com.familyfund.core.export.TabularReportExporter;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.internal.dto.response.FinancialVoucherRow;
import com.familyfund.event.internal.dto.response.FinancialVouchersReportResponse;
import com.familyfund.event.internal.dto.response.FinancialVouchersReportSummary;
import com.familyfund.event.internal.entity.Event;
import com.familyfund.event.internal.repository.EventRepository;
import com.familyfund.event.internal.repository.FinancialVoucherReportRepository;
import com.familyfund.event.internal.repository.FinancialVoucherReportRepository.FinancialVoucherProjection;
import com.familyfund.event.internal.security.EventSecurity;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Báo cáo chứng từ tài chính sự kiện (US-70).
 *
 * <p>Một truy vấn native gom cả ba loại chứng từ (tạm ứng, thu công đức, chi quyết toán) về cùng bộ cột, rồi tầng này
 * tính cân đối thu — chi theo đúng công thức của báo cáo minh bạch US-14 để hai báo cáo không mâu thuẫn.</p>
 *
 * <p>Tổng hợp (summary) luôn tính trên **toàn bộ** chứng từ của sự kiện; bộ lọc `voucherType` chỉ thu hẹp danh sách
 * hiển thị, vì lọc "chỉ xem phiếu chi" không được phép làm thay đổi kết quả cân đối thu chi.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FinancialVouchersReportServiceImpl implements FinancialVouchersReportService {

    static final String TYPE_ADVANCE = "Advance";
    static final String TYPE_CONTRIBUTION = "Contribution";
    static final String TYPE_SETTLEMENT = "Settlement";
    private static final Set<String> VOUCHER_TYPES = Set.of(TYPE_ADVANCE, TYPE_CONTRIBUTION, TYPE_SETTLEMENT);

    private static final Set<String> SPENT_SETTLEMENT_STATUSES = Set.of("Valid", "Settled");
    private static final Set<String> PENDING_SETTLEMENT_STATUSES =
            Set.of("ChoDoiSoat", "PendingReview", "NeedsExplanation");
    private static final Set<String> SETTLED_IN_KIND_STATUSES = Set.of("Consumed", "AddedToCommonAssets", "Returned");
    private static final Set<String> SETTLED_ADVANCE_STATUSES = Set.of("Valid", "Settled", "DaTatToan");

    private static final ZoneId CLAN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(CLAN_ZONE);
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(CLAN_ZONE);

    /** Nhãn tiếng Việt cho tệp in; JSON giữ nguyên giá trị gốc trong CSDL để còn đối chiếu. */
    private static final Map<String, String> STATUS_LABELS = Map.ofEntries(
            Map.entry("PendingSettlement", "Chờ quyết toán"),
            Map.entry("Overdue", "Quá hạn"),
            Map.entry("ChoGiaoTien", "Chờ giao tiền"),
            Map.entry("ChuaTatToan", "Chưa tất toán"),
            Map.entry("DaTatToan", "Đã tất toán"),
            Map.entry("ChoDoiSoat", "Chờ đối soát"),
            Map.entry("PendingReview", "Chờ duyệt"),
            Map.entry("Valid", "Hợp lệ"),
            Map.entry("NeedsExplanation", "Cần giải trình"),
            Map.entry("Settled", "Đã tất toán"),
            Map.entry("Received", "Đã thu"),
            Map.entry("Pending", "Chờ xử lý"),
            Map.entry("Consumed", "Đã dùng"),
            Map.entry("Returned", "Đã trả lại"),
            Map.entry("AddedToCommonAssets", "Nhập tài sản chung"));
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    /** Trần số dòng của một lần xuất tệp / một trang, tránh tràn số khi tính chỉ số phân trang. */
    static final int MAX_PAGE_SIZE = 10_000;

    private final FinancialVoucherReportRepository financialVoucherReportRepository;
    private final EventRepository eventRepository;
    private final TabularReportExporter reportExporter;
    private final CurrentUserProvider currentUserProvider;
    private final EventSecurity eventSecurity;
    private final GenealogyQueryService genealogyQueryService;

    @Override
    public FinancialVouchersReportResponse getFinancialVouchers(String eventId, String voucherType, int page, int size) {
        Event event = requireEvent(eventId);
        String normalizedType = normalizeVoucherType(voucherType);

        boolean fullAccess = currentUserProvider.hasAuthority(SystemRoles.ADMIN)
                || currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)
                || eventSecurity.hasContextualReadRole(
                        event.getEventId(), EventRole.EventTreasurer, EventRole.HeadOfOrganizer);

        if (!fullAccess && !currentUserProvider.hasAuthority(SystemRoles.BRANCH_HEAD)) {
            throw new AccessDeniedException("Bạn không có quyền xem báo cáo chứng từ tài chính của sự kiện này");
        }

        List<FinancialVoucherRow> allVouchers = financialVoucherReportRepository.findVouchersByEventId(event.getEventId())
                .stream()
                .map(this::toRow)
                .toList();

        List<FinancialVoucherRow> scopedVouchers;
        FinancialVouchersReportSummary summary;
        if (fullAccess) {
            scopedVouchers = allVouchers;
            summary = summarize(event.getEventId(), scopedVouchers);
        } else {
            scopedVouchers = filterVouchersToManagedSubtree(event.getClanId(), allVouchers);
            summary = summarizeScoped(scopedVouchers);
        }

        List<FinancialVoucherRow> filtered = normalizedType == null
                ? scopedVouchers
                : scopedVouchers.stream().filter(row -> normalizedType.equals(row.voucherType())).toList();

        int safePage = Math.max(page, 0);
        int safeSize = size > 0 ? Math.min(size, MAX_PAGE_SIZE) : 50;
        long offset = (long) safePage * safeSize;
        int fromIndex = (int) Math.min(offset, filtered.size());
        int toIndex = (int) Math.min(offset + safeSize, filtered.size());
        List<FinancialVoucherRow> pageRows = filtered.subList(fromIndex, toIndex);

        int totalPages = filtered.isEmpty() ? 0 : (int) Math.ceil((double) filtered.size() / safeSize);

        return new FinancialVouchersReportResponse(
                Instant.now(),
                new FinancialVouchersReportResponse.EventRef(
                        event.getEventId(), event.getEventName(), event.getClanId(), event.getStatus(),
                        event.getEventDatetime(), event.getClosedAt(), event.getLocation()),
                new FinancialVouchersReportResponse.ReportFilters(normalizedType),
                summary,
                pageRows,
                new FinancialVouchersReportResponse.PageMeta(safePage, safeSize, filtered.size(), totalPages));
    }

    @Override
    public ExportFile exportFinancialVouchers(String eventId, String voucherType, String format) {
        // Render from the same response the JSON endpoint returns (with a page big enough to hold every voucher).
        FinancialVouchersReportResponse report = getFinancialVouchers(eventId, voucherType, 0, MAX_PAGE_SIZE);
        return reportExporter.render(toDocument(report), format);
    }

    // ------------------------------------------------------------------ totals

    private FinancialVouchersReportSummary summarize(String eventId, List<FinancialVoucherRow> vouchers) {
        FinancialVoucherReportRepository.IncomeProjection income = financialVoucherReportRepository.summarizeIncome(eventId);
        BigDecimal cashIncome = income != null && income.getCashIncome() != null ? income.getCashIncome() : ZERO;
        BigDecimal inKindIncome = income != null && income.getInKindIncome() != null ? income.getInKindIncome() : ZERO;
        return summarizeWithIncome(vouchers, cashIncome, inKindIncome);
    }

    private FinancialVouchersReportSummary summarizeScoped(List<FinancialVoucherRow> vouchers) {
        BigDecimal cashIncome = ZERO;
        BigDecimal inKindIncome = ZERO;
        for (FinancialVoucherRow row : vouchers) {
            if (!TYPE_CONTRIBUTION.equals(row.voucherType())) {
                continue;
            }
            BigDecimal amount = row.amount() != null ? row.amount() : ZERO;
            if ("Received".equals(row.status())) {
                cashIncome = cashIncome.add(amount);
            } else if (!"Returned".equals(row.status())) {
                inKindIncome = inKindIncome.add(amount);
            }
        }
        return summarizeWithIncome(vouchers, cashIncome, inKindIncome);
    }

    private List<FinancialVoucherRow> filterVouchersToManagedSubtree(String clanId, List<FinancialVoucherRow> vouchers) {
        String callerMemberId = currentUserProvider.currentMemberId()
                .filter(id -> !id.isBlank())
                .orElseThrow(() -> new AccessDeniedException(
                        "Tài khoản Trưởng chi chưa liên kết hồ sơ thành viên"));
        List<String> managed = genealogyQueryService.getBranchIdsManagedByMember(clanId, callerMemberId);
        if (managed == null || managed.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> managedBranchIds = new LinkedHashSet<>();
        for (String branchId : managed) {
            if (branchId != null && !branchId.isBlank()) {
                managedBranchIds.add(branchId.trim());
            }
        }
        if (managedBranchIds.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> personIds = vouchers.stream()
                .map(FinancialVoucherRow::relatedPersonId)
                .filter(Objects::nonNull)
                .filter(id -> !id.isBlank())
                .collect(java.util.stream.Collectors.toSet());
        if (personIds.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, MemberSummaryDto> summaries = genealogyQueryService.findMemberSummaries(personIds);
        if (summaries == null || summaries.isEmpty()) {
            return Collections.emptyList();
        }
        return vouchers.stream()
                .filter(row -> {
                    String personId = row.relatedPersonId();
                    if (personId == null || personId.isBlank()) {
                        return false;
                    }
                    MemberSummaryDto member = summaries.get(personId);
                    return member != null
                            && member.branchId() != null
                            && managedBranchIds.contains(member.branchId().trim());
                })
                .toList();
    }

    private FinancialVouchersReportSummary summarizeWithIncome(
            List<FinancialVoucherRow> vouchers, BigDecimal cashIncome, BigDecimal inKindIncome) {
        BigDecimal totalIncome = cashIncome.add(inKindIncome);

        BigDecimal totalExpense = ZERO;
        BigDecimal pendingExpense = ZERO;
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, BigDecimal> amounts = new LinkedHashMap<>();
        counts.put(TYPE_ADVANCE, new int[]{0, 0});
        counts.put(TYPE_CONTRIBUTION, new int[]{0, 0});
        counts.put(TYPE_SETTLEMENT, new int[]{0, 0});
        amounts.put(TYPE_ADVANCE, ZERO);
        amounts.put(TYPE_CONTRIBUTION, ZERO);
        amounts.put(TYPE_SETTLEMENT, ZERO);

        for (FinancialVoucherRow row : vouchers) {
            String type = row.voucherType();
            int[] typeCounts = counts.computeIfAbsent(type, key -> new int[]{0, 0});
            typeCounts[0]++;
            if (row.settled()) {
                typeCounts[1]++;
            }
            amounts.merge(type, row.amount() != null ? row.amount() : ZERO, BigDecimal::add);

            if (TYPE_SETTLEMENT.equals(type)) {
                if (SPENT_SETTLEMENT_STATUSES.contains(row.status())) {
                    totalExpense = totalExpense.add(row.amount() != null ? row.amount() : ZERO);
                } else if (PENDING_SETTLEMENT_STATUSES.contains(row.status())) {
                    pendingExpense = pendingExpense.add(row.amount() != null ? row.amount() : ZERO);
                }
            }
        }

        BigDecimal balance = totalIncome.subtract(totalExpense);
        String balanceStatus = balance.signum() > 0 ? "SURPLUS" : (balance.signum() < 0 ? "DEFICIT" : "BALANCED");

        List<FinancialVouchersReportSummary.TypeTotal> byType = new ArrayList<>();
        for (String type : List.of(TYPE_ADVANCE, TYPE_CONTRIBUTION, TYPE_SETTLEMENT)) {
            int[] typeCounts = counts.getOrDefault(type, new int[]{0, 0});
            if (typeCounts[0] == 0) {
                continue;
            }
            byType.add(new FinancialVouchersReportSummary.TypeTotal(
                    type, typeCounts[0], amounts.getOrDefault(type, ZERO).setScale(2, RoundingMode.HALF_UP),
                    typeCounts[1]));
        }

        return new FinancialVouchersReportSummary(
                totalIncome.setScale(2, RoundingMode.HALF_UP),
                cashIncome.setScale(2, RoundingMode.HALF_UP),
                inKindIncome.setScale(2, RoundingMode.HALF_UP),
                totalExpense.setScale(2, RoundingMode.HALF_UP),
                pendingExpense.setScale(2, RoundingMode.HALF_UP),
                balance.setScale(2, RoundingMode.HALF_UP),
                balanceStatus,
                balance.signum() == 0,
                vouchers.size(),
                counts.getOrDefault(TYPE_ADVANCE, new int[]{0, 0})[0],
                counts.getOrDefault(TYPE_CONTRIBUTION, new int[]{0, 0})[0],
                counts.getOrDefault(TYPE_SETTLEMENT, new int[]{0, 0})[0],
                byType);
    }

    // ------------------------------------------------------------------ mapping

    private FinancialVoucherRow toRow(FinancialVoucherProjection projection) {
        String type = projection.getVoucherType();
        String status = projection.getStatus();
        return new FinancialVoucherRow(
                type,
                projection.getVoucherId(),
                projection.getVoucherCode(),
                projection.getIssuedAt(),
                projection.getRelatedPersonId(),
                projection.getRelatedPersonName(),
                projection.getAmount() != null ? projection.getAmount() : ZERO,
                status,
                isSettled(type, status),
                projection.getReferenceLabel(),
                projection.getPaymentMethod(),
                projection.getNotes(),
                projection.getInvoiceUrl(),
                projection.getSettlementDeadline());
    }

    /** "Đã tất toán" theo loại chứng từ: phiếu chi hợp lệ/tất toán, tạm ứng đã có phiếu chi, phiếu thu đã ghi nhận. */
    private boolean isSettled(String type, String status) {
        if (status == null) {
            return false;
        }
        return switch (type) {
            case TYPE_SETTLEMENT -> SPENT_SETTLEMENT_STATUSES.contains(status);
            case TYPE_ADVANCE -> SETTLED_ADVANCE_STATUSES.contains(status);
            case TYPE_CONTRIBUTION -> "Received".equals(status) || SETTLED_IN_KIND_STATUSES.contains(status);
            default -> false;
        };
    }

    // ------------------------------------------------------------------ export

    private ReportDocument toDocument(FinancialVouchersReportResponse report) {
        List<ReportColumn> columns = List.of(
                new ReportColumn("STT", 4f, CellKind.NUMBER),
                new ReportColumn("Loại chứng từ", 11f, CellKind.TEXT),
                new ReportColumn("Mã phiếu", 14f, CellKind.TEXT),
                new ReportColumn("Ngày lập", 10f, CellKind.TEXT),
                new ReportColumn("Người liên quan", 17f, CellKind.TEXT),
                new ReportColumn("Số tiền (đ)", 12f, CellKind.MONEY),
                new ReportColumn("Trạng thái", 14f, CellKind.TEXT),
                new ReportColumn("Tất toán", 10f, CellKind.TEXT),
                new ReportColumn("Hạng mục / Sự kiện", 18f, CellKind.TEXT),
                new ReportColumn("Hình thức", 9f, CellKind.TEXT),
                new ReportColumn("Ghi chú", 16f, CellKind.TEXT));

        List<List<ReportCell>> rows = new ArrayList<>();
        int index = 1;
        for (FinancialVoucherRow row : report.vouchers()) {
            rows.add(List.of(
                    ReportCell.number(index++),
                    ReportCell.text(voucherTypeLabel(row.voucherType())),
                    ReportCell.text(row.voucherCode()),
                    ReportCell.text(row.issuedAt() != null ? DATE_FMT.format(row.issuedAt()) : ""),
                    ReportCell.text(row.relatedPersonName()),
                    ReportCell.money(row.amount()),
                    ReportCell.text(statusLabel(row.status())),
                    ReportCell.text(row.settled() ? "Đã tất toán" : "Chưa"),
                    ReportCell.text(row.referenceLabel()),
                    ReportCell.text(row.paymentMethod()),
                    ReportCell.text(row.notes())));
        }

        List<ReportCell> totals = List.of(
                ReportCell.empty(),
                ReportCell.text("TỔNG CỘNG"),
                ReportCell.text(report.vouchers().size() + " chứng từ"),
                ReportCell.empty(),
                ReportCell.empty(),
                // cộng mọi loại chứng từ: chỉ để đối chiếu số dòng, cân đối thu-chi nằm ở khối trên
                ReportCell.money(report.vouchers().stream()
                        .map(FinancialVoucherRow::amount)
                        .reduce(ZERO, BigDecimal::add)),
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.empty(),
                ReportCell.text("tổng mọi loại — cân đối ở khối trên"));

        List<String> meta = new ArrayList<>();
        meta.add("Sự kiện: " + report.event().eventName() + " (" + report.event().eventId() + ")"
                + " • Trạng thái: " + (report.event().status() != null ? report.event().status().name() : "—"));
        if (report.event().eventDatetime() != null) {
            meta.add("Thời gian: " + DATE_TIME_FMT.format(report.event().eventDatetime()));
        }
        if (report.event().location() != null) {
            meta.add("Địa điểm: " + report.event().location());
        }
        meta.add("Lọc loại chứng từ: " + (report.filters().voucherType() != null
                ? voucherTypeLabel(report.filters().voucherType()) : "tất cả"));
        meta.add("Xuất lúc: " + DATE_TIME_FMT.format(report.generatedAt()));

        FinancialVouchersReportSummary summary = report.summary();
        List<ReportColumn> summaryColumns = List.of(
                new ReportColumn("Khoản mục", 40f, CellKind.TEXT),
                new ReportColumn("Số tiền (đ)", 18f, CellKind.MONEY),
                new ReportColumn("Ghi chú", 30f, CellKind.TEXT));
        List<List<ReportCell>> summaryRows = List.of(
                List.of(ReportCell.text("Tổng thu tiền mặt"), ReportCell.money(summary.cashIncome()),
                        ReportCell.text("")),
                List.of(ReportCell.text("Tổng quy đổi hiện vật"), ReportCell.money(summary.inKindIncome()),
                        ReportCell.text("không gồm hiện vật đã trả lại")),
                List.of(ReportCell.text("TỔNG THU"), ReportCell.money(summary.totalIncome()),
                        ReportCell.text("")),
                List.of(ReportCell.text("Tổng chi đã tất toán"), ReportCell.money(summary.totalExpense()),
                        ReportCell.text("phiếu chi Valid/Settled")),
                List.of(ReportCell.text("Chi chờ đối soát"), ReportCell.money(summary.pendingExpense()),
                        ReportCell.text("chưa cộng vào tổng chi")),
                List.of(ReportCell.text("CÂN ĐỐI THU - CHI"), ReportCell.money(summary.balance()),
                        ReportCell.text(summary.balanceStatus())));

        return new ReportDocument(
                "bang-ke-chung-tu-tai-chinh",
                "BẢNG KÊ CHỨNG TỪ TÀI CHÍNH SỰ KIỆN",
                meta,
                List.of(
                        new ReportSection("KIỂM TRA CÂN ĐỐI THU - CHI", summaryColumns, summaryRows, null),
                        new ReportSection("BẢNG KÊ CHỨNG TỪ", columns, rows, totals)));
    }

    private String statusLabel(String status) {
        if (status == null) {
            return "—";
        }
        return STATUS_LABELS.getOrDefault(status, status);
    }

    private String voucherTypeLabel(String voucherType) {
        if (voucherType == null) {
            return "—";
        }
        return switch (voucherType) {
            case TYPE_ADVANCE -> "Tạm ứng";
            case TYPE_CONTRIBUTION -> "Thu công đức";
            case TYPE_SETTLEMENT -> "Chi quyết toán";
            default -> voucherType;
        };
    }

    // ------------------------------------------------------------------ helpers

    private Event requireEvent(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            throw new BadRequestException("Tham số 'eventId' là bắt buộc");
        }
        String clanId = TenantContext.getClanId();
        return eventRepository.findByEventIdAndClanId(eventId.trim(), clanId)
                .orElseThrow(() -> new ResourceNotFoundException("Event not found with ID: " + eventId.trim()));
    }

    private String normalizeVoucherType(String voucherType) {
        if (voucherType == null || voucherType.isBlank()) {
            return null;
        }
        String normalized = voucherType.trim();
        for (String candidate : VOUCHER_TYPES) {
            if (candidate.equalsIgnoreCase(normalized)) {
                return candidate;
            }
        }
        throw new BadRequestException("Loại chứng từ không hợp lệ: '" + voucherType
                + "'. Chỉ chấp nhận: " + String.join(", ", TYPE_ADVANCE, TYPE_CONTRIBUTION, TYPE_SETTLEMENT));
    }
}