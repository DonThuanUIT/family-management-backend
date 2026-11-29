package com.familyfund.event.internal.service;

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

import java.util.List;

/**
 * Service contract for managing family events, status transitions, personnel assignments,
 * and budget comparison / overrun warnings.
 */
public interface EventService {

    EventResponse createEvent(CreateEventRequest request);

    EventResponse updateEvent(String eventId, UpdateEventRequest request);

    EventResponse updateEventStatus(String eventId, UpdateEventStatusRequest request);

    List<EventPersonnelResponse> assignPersonnel(String eventId, AssignPersonnelRequest request);

    EventDetailResponse getEventDetail(String eventId);

    List<EventResponse> listEvents();

    List<EventNotificationResponse> getEventNotifications(String eventId);

    /**
     * Tổng hợp và so sánh {@code estimated_budget} của sự kiện với tổng {@code advance_budget} (công việc),
     * tổng {@code advance_amount} (tạm ứng) và {@code actual_expense_amount} (thực chi);
     * trả về cờ cảnh báo ngay khi tổng tạm ứng/thực chi vượt mức dự kiến (US-37).
     *
     * @param eventId Mã sự kiện cần tổng hợp ngân sách
     * @return {@link EventBudgetSummaryResponse} chứa báo cáo so sánh ngân sách và cờ cảnh báo
     */
    EventBudgetSummaryResponse getEventBudgetSummary(String eventId);

    /**
     * Quét tự động các điều kiện trước khi khóa sổ sự kiện: kiểm tra các khoản chi NeedsExplanation,
     * tạm ứng chưa tất toán, và công việc chưa hoàn thành (US-57).
     *
     * @param eventId Mã sự kiện cần kiểm tra điều kiện khóa sổ
     * @return {@link EventLockPrecheckResponse} báo cáo chi tiết tồn đọng
     */
    EventLockPrecheckResponse getLockPrecheck(String eventId);

    /**
     * Trả về báo cáo minh bạch thu chi của sự kiện ở chế độ Read-only:
     * tổng thu tiền mặt, tổng quy đổi hiện vật, chi tiết các khoản chi thực tế, và thặng dư/thâm hụt (US-14).
     *
     * @param eventId Mã sự kiện cần lập báo cáo minh bạch
     * @return {@link EventTransparencyReportResponse} báo cáo minh bạch Read-only
     */
    EventTransparencyReportResponse getTransparencyReport(String eventId);
}
