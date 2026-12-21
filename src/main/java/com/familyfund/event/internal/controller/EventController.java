package com.familyfund.event.internal.controller;

import com.familyfund.core.dto.ApiResponse;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.dto.request.AssignPersonnelRequest;
import com.familyfund.event.internal.dto.request.CreateEventRequest;
import com.familyfund.event.internal.dto.request.UpdateEventRequest;
import com.familyfund.event.internal.dto.request.UpdateEventStatusRequest;
import com.familyfund.event.internal.dto.response.EventBudgetSummaryResponse;
import com.familyfund.event.internal.dto.response.EventDetailResponse;
import com.familyfund.event.internal.dto.response.EventLockPrecheckResponse;
import com.familyfund.event.internal.dto.response.EventNotificationResponse;
import com.familyfund.event.internal.dto.response.EventPersonnelResponse;
import com.familyfund.event.internal.dto.response.EventResponse;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse;
import com.familyfund.event.internal.service.EventService;
import com.familyfund.event.internal.service.EventTransparencyExportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST Controller for managing family events, status transitions, personnel assignments,
 * event notifications / schedule updates, and budget comparison / overrun warnings.
 */
@RestController
@RequestMapping({"/api/v1/events", "/api/events"})
@RequiredArgsConstructor
public class EventController {

    private final EventService eventService;
    private final EventTransparencyExportService eventTransparencyExportService;

    /**
     * Khởi tạo sự kiện mới (chỉ Trưởng tộc và Admin).
     */
    @PostMapping
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<EventResponse>> createEvent(@Valid @RequestBody CreateEventRequest request) {
        EventResponse response = eventService.createEvent(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response, "Khởi tạo sự kiện thành công"));
    }

    /**
     * Cập nhật thông tin sự kiện và phát thông báo nếu có thay đổi thời gian hoặc địa điểm.
     */
    @PutMapping("/{eventId}")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN') or @eventSecurity.hasContextualRole(#eventId, 'HeadOfOrganizer')")
    public ResponseEntity<ApiResponse<EventResponse>> updateEvent(
            @PathVariable String eventId,
            @Valid @RequestBody UpdateEventRequest request) {
        EventResponse response = eventService.updateEvent(eventId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật thông tin sự kiện thành công"));
    }

    /**
     * Lấy danh sách sự kiện của dòng họ hiện tại.
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<EventResponse>>> listEvents() {
        List<EventResponse> response = eventService.listEvents();
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    /**
     * Xem thông tin chi tiết sự kiện kèm danh sách ban tổ chức và thủ quỹ.
     */
    @GetMapping("/{eventId}")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<EventDetailResponse>> getEventDetail(@PathVariable String eventId) {
        EventDetailResponse response = eventService.getEventDetail(eventId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    /**
     * Chuyển đổi trạng thái vòng đời sự kiện (Trưởng tộc, Admin, hoặc Trưởng ban tổ chức sự kiện).
     */
    @PatchMapping("/{eventId}/status")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN') or (#request.status != T(com.familyfund.event.api.dto.EventStatus).Closed and @eventSecurity.hasContextualRole(#eventId, 'HeadOfOrganizer'))")
    public ResponseEntity<ApiResponse<EventResponse>> updateEventStatus(
            @PathVariable String eventId,
            @Valid @RequestBody UpdateEventStatusRequest request) {
        EventResponse response = eventService.updateEventStatus(eventId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật trạng thái sự kiện thành công"));
    }

    /**
     * API đóng và khóa sổ sự kiện (US-21, US-55).
     * Bị chặn nếu còn khoản chi NeedsExplanation chưa giải trình hợp lệ.
     */
    @RequestMapping(path = "/{eventId}/close", method = {RequestMethod.PUT, RequestMethod.POST})
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN') or @eventSecurity.hasContextualRole(#eventId, 'EventTreasurer')")
    public ResponseEntity<ApiResponse<EventResponse>> closeEvent(@PathVariable String eventId) {
        UpdateEventStatusRequest request = new UpdateEventStatusRequest(EventStatus.Closed);
        EventResponse response = eventService.updateEventStatus(eventId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Khóa sổ sự kiện thành công"));
    }

    /**
     * API quét tự động kiểm tra điều kiện trước khi khóa sổ sự kiện (US-57).
     * Chặn khóa sổ nếu còn khoản NeedsExplanation, còn tạm ứng chưa tất toán, hoặc công việc chưa xử lý;
     * trả về danh sách chi tiết các khoản tồn đọng.
     */
    @GetMapping({
            "/{eventId}/lock-precheck",
            "/{eventId}/precheck-close",
            "/{eventId}/close-precheck"
    })
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN') or @eventSecurity.hasContextualReadRole(#eventId, 'HeadOfOrganizer', 'EventTreasurer')")
    public ResponseEntity<ApiResponse<EventLockPrecheckResponse>> getLockPrecheck(@PathVariable String eventId) {
        EventLockPrecheckResponse response = eventService.getLockPrecheck(eventId);
        return ResponseEntity.ok(ApiResponse.success(response, "Quét kiểm tra điều kiện khóa sổ thành công"));
    }

    /**
     * Chỉ định Ban tổ chức và Thủ quỹ gắn riêng với sự kiện (chỉ Trưởng tộc và Admin).
     */
    @PostMapping("/{eventId}/personnel")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<EventPersonnelResponse>>> assignPersonnel(
            @PathVariable String eventId,
            @Valid @RequestBody AssignPersonnelRequest request) {
        List<EventPersonnelResponse> response = eventService.assignPersonnel(eventId, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Chỉ định ban tổ chức và thủ quỹ thành công"));
    }

    /**
     * Xem lịch sử thông báo đã phát đi của sự kiện.
     */
    @GetMapping("/{eventId}/notifications")
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<List<EventNotificationResponse>>> getEventNotifications(
            @PathVariable String eventId) {
        List<EventNotificationResponse> response = eventService.getEventNotifications(eventId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    /**
     * Tổng hợp và so sánh {@code estimated_budget} của sự kiện với tổng {@code advance_budget} (công việc),
     * tổng {@code advance_amount} (tạm ứng) và {@code actual_expense_amount} (thực chi);
     * trả về cờ cảnh báo ngay khi tổng tạm ứng/thực chi vượt mức dự kiến (US-37).
     */
    @GetMapping({
            "/{eventId}/budget-summary",
            "/{eventId}/budget"
    })
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<EventBudgetSummaryResponse>> getEventBudgetSummary(
            @PathVariable String eventId
    ) {
        EventBudgetSummaryResponse response = eventService.getEventBudgetSummary(eventId);
        return ResponseEntity.ok(ApiResponse.success(
                response,
                "Tổng hợp và so sánh ngân sách sự kiện thành công"
        ));
    }

    /**
     * Trả về báo cáo minh bạch thu chi của sự kiện ở chế độ Read-only (US-14):
     * tổng thu tiền mặt, tổng quy đổi hiện vật, chi tiết các khoản chi thực tế và thặng dư/thâm hụt.
     */
    @GetMapping({
            "/{eventId}/transparency-report",
            "/{eventId}/transparency"
    })
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<ApiResponse<EventTransparencyReportResponse>> getTransparencyReport(
            @PathVariable String eventId
    ) {
        EventTransparencyReportResponse response = eventService.getTransparencyReport(eventId);
        return ResponseEntity.ok(ApiResponse.success(
                response,
                "Lấy báo cáo minh bạch thu chi sự kiện thành công"
        ));
    }

    /**
     * Tải/in báo cáo minh bạch thu chi của sự kiện dưới dạng tệp (US-14): Excel, CSV hoặc PDF.
     *
     * <p>Cùng dữ liệu với endpoint JSON ở trên — nút "tải/in bản báo cáo" trên {@code BaoCaoTaiChinhUI} gọi đường này.
     * Mở cho mọi vai trò trong dòng họ, giống bản xem trên giao diện.</p>
     *
     * @param format {@code xlsx} (mặc định) | {@code csv} | {@code pdf}
     */
    @GetMapping({
            "/{eventId}/transparency-report/export",
            "/{eventId}/transparency/export"
    })
    @PreAuthorize("hasAnyRole('CLAN_HEAD', 'BRANCH_HEAD', 'MEMBER', 'ADMIN')")
    public ResponseEntity<byte[]> exportTransparencyReport(
            @PathVariable String eventId,
            @RequestParam(name = "format", required = false, defaultValue = "xlsx") String format
    ) {
        EventTransparencyReportResponse report = eventService.getTransparencyReport(eventId);
        com.familyfund.core.export.ExportFile file = eventTransparencyExportService.export(report, format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, file.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.filename() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(file.content());
    }
}
