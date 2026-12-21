package com.familyfund.event.internal.controller;

import org.junit.jupiter.api.Tag;

import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.event.api.dto.EventRole;
import com.familyfund.event.api.dto.EventStatus;
import com.familyfund.event.internal.dto.request.AssignPersonnelRequest;
import com.familyfund.event.internal.dto.request.CreateEventRequest;
import com.familyfund.event.internal.dto.request.UpdateEventRequest;
import com.familyfund.event.internal.dto.request.UpdateEventStatusRequest;
import com.familyfund.event.internal.dto.response.EventDetailResponse;
import com.familyfund.event.internal.dto.response.EventNotificationResponse;
import com.familyfund.event.internal.dto.response.EventPersonnelResponse;
import com.familyfund.event.internal.dto.response.EventResponse;
import com.familyfund.event.internal.dto.response.EventTransparencyReportResponse;
import com.familyfund.event.internal.service.EventService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class EventControllerTest {

    private static final String EVENT_ID = "EVT_TEST_123";

    private MockMvc mockMvc;

    @Mock
    private EventService eventService;
    @Mock
    private com.familyfund.event.internal.service.EventTransparencyExportService eventTransparencyExportService;

    @InjectMocks
    private EventController eventController;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders
                .standaloneSetup(eventController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    @DisplayName("POST /api/v1/events - 201 Created on valid payload")
    void createEventSuccess() throws Exception {
        EventResponse response = new EventResponse(
                EVENT_ID, "CLAN_1", "Giỗ Tổ 2026", Instant.parse("2026-04-26T08:00:00Z"),
                "10/03 Bính Ngọ", "Từ đường họ Nguyễn", BigDecimal.valueOf(50_000_000),
                "Mô tả", EventStatus.Draft, "ACC_1", null);

        when(eventService.createEvent(any(CreateEventRequest.class))).thenReturn(response);

        String payload = """
                {
                    "eventName": "Giỗ Tổ 2026",
                    "eventDatetime": "2026-04-26T08:00:00Z",
                    "eventDateLunar": "10/03 Bính Ngọ",
                    "location": "Từ đường họ Nguyễn",
                    "estimatedBudget": 50000000.00,
                    "description": "Mô tả"
                }
                """;

        mockMvc.perform(post("/api/v1/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(EVENT_ID))
                .andExpect(jsonPath("$.data.eventName").value("Giỗ Tổ 2026"))
                .andExpect(jsonPath("$.data.status").value("Draft"));

        verify(eventService).createEvent(any(CreateEventRequest.class));
    }

    @Test
    @DisplayName("POST /api/v1/events - 400 Bad Request when required fields are missing")
    void createEventMissingFields() throws Exception {
        String payload = """
                {
                    "eventName": "",
                    "location": ""
                }
                """;

        mockMvc.perform(post("/api/v1/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("PUT /api/v1/events/{id} - 200 OK on valid update payload")
    void updateEventSuccess() throws Exception {
        EventResponse response = new EventResponse(
                EVENT_ID, "CLAN_1", "Giỗ Tổ 2026 (Mới)", Instant.parse("2026-04-27T08:00:00Z"),
                "11/03 Bính Ngọ", "Từ đường Đại Tộc", BigDecimal.valueOf(60_000_000),
                "Cập nhật", EventStatus.Draft, "ACC_1", null);

        when(eventService.updateEvent(eq(EVENT_ID), any(UpdateEventRequest.class))).thenReturn(response);

        String payload = """
                {
                    "eventName": "Giỗ Tổ 2026 (Mới)",
                    "eventDatetime": "2026-04-27T08:00:00Z",
                    "eventDateLunar": "11/03 Bính Ngọ",
                    "location": "Từ đường Đại Tộc",
                    "estimatedBudget": 60000000.00,
                    "description": "Cập nhật"
                }
                """;

        mockMvc.perform(put("/api/v1/events/{id}", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventName").value("Giỗ Tổ 2026 (Mới)"))
                .andExpect(jsonPath("$.data.location").value("Từ đường Đại Tộc"));

        verify(eventService).updateEvent(eq(EVENT_ID), any(UpdateEventRequest.class));
    }

    @Test
    @DisplayName("PUT /api/v1/events/{id} - 400 Bad Request on invalid update payload")
    void updateEventInvalidPayload() throws Exception {
        String payload = """
                {
                    "eventName": "",
                    "location": ""
                }
                """;

        mockMvc.perform(put("/api/v1/events/{id}", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("GET /api/v1/events - 200 OK with list of events including personnel")
    void listEvents() throws Exception {
        EventPersonnelResponse personnel = new EventPersonnelResponse(
                EVENT_ID, "MEM_1", "Nguyễn Văn A", EventRole.EventTreasurer, false, Instant.parse("2026-04-01T00:00:00Z"));
        EventResponse response = new EventResponse(
                EVENT_ID, "CLAN_1", "Giỗ Tổ", Instant.parse("2026-04-26T08:00:00Z"),
                null, "Từ đường", BigDecimal.ZERO, null, EventStatus.Draft, "ACC_1", null,
                null, 100, 20, 80, List.of(personnel));
        when(eventService.listEvents()).thenReturn(List.of(response));

        mockMvc.perform(get("/api/v1/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].eventId").value(EVENT_ID))
                .andExpect(jsonPath("$.data[0].currentAttendees").value(20))
                .andExpect(jsonPath("$.data[0].remainingSlots").value(80))
                .andExpect(jsonPath("$.data[0].personnel[0].memberId").value("MEM_1"))
                .andExpect(jsonPath("$.data[0].personnel[0].memberName").value("Nguyễn Văn A"))
                .andExpect(jsonPath("$.data[0].personnel[0].eventRole").value("EventTreasurer"))
                .andExpect(jsonPath("$.data[0].personnel[0].isReadOnly").value(false));
    }

    @Test
    @DisplayName("GET /api/v1/events/{id} - 200 OK with detail")
    void getEventDetailSuccess() throws Exception {
        EventDetailResponse response = new EventDetailResponse(
                EVENT_ID, "CLAN_1", "Giỗ Tổ", Instant.parse("2026-04-26T08:00:00Z"),
                null, "Từ đường", BigDecimal.ZERO, null, EventStatus.Draft, "ACC_1", null, List.of());
        when(eventService.getEventDetail(EVENT_ID)).thenReturn(response);

        mockMvc.perform(get("/api/v1/events/{id}", EVENT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(EVENT_ID));
    }

    @Test
    @DisplayName("GET /api/v1/events/{id} - 404 Not Found when event missing")
    void getEventDetailNotFound() throws Exception {
        when(eventService.getEventDetail(EVENT_ID))
                .thenThrow(new ResourceNotFoundException("Không tìm thấy sự kiện"));

        mockMvc.perform(get("/api/v1/events/{id}", EVENT_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("PATCH /api/v1/events/{id}/status - 200 OK on valid status update")
    void updateEventStatusSuccess() throws Exception {
        EventResponse response = new EventResponse(
                EVENT_ID, "CLAN_1", "Giỗ Tổ", Instant.parse("2026-04-26T08:00:00Z"),
                null, "Từ đường", BigDecimal.ZERO, null, EventStatus.RegistrationOpen, "ACC_1", null);
        when(eventService.updateEventStatus(eq(EVENT_ID), any(UpdateEventStatusRequest.class))).thenReturn(response);

        mockMvc.perform(patch("/api/v1/events/{id}/status", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"RegistrationOpen\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("RegistrationOpen"));
    }

    @Test
    @DisplayName("PATCH /api/v1/events/{id}/status - 400 Bad Request on illegal transition")
    void updateEventStatusIllegalTransition() throws Exception {
        when(eventService.updateEventStatus(eq(EVENT_ID), any(UpdateEventStatusRequest.class)))
                .thenThrow(new BusinessRuleException("Không thể chuyển đổi trạng thái"));

        mockMvc.perform(patch("/api/v1/events/{id}/status", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"Ongoing\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("S4-03: PATCH /api/v1/events/{id}/status blocks Closed for HeadOfOrganizer via @PreAuthorize and maps AccessDeniedException to 403")
    void updateEventStatusBlocksClosedForHeadOfOrganizer() throws Exception {
        var method = EventController.class.getMethod("updateEventStatus", String.class, UpdateEventStatusRequest.class);
        var preAuthorize = method.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class);
        org.junit.jupiter.api.Assertions.assertNotNull(preAuthorize);
        org.junit.jupiter.api.Assertions.assertTrue(
                preAuthorize.value().contains("#request.status != T(com.familyfund.event.api.dto.EventStatus).Closed"),
                "PATCH /status must exclude Closed for HeadOfOrganizer");

        when(eventService.updateEventStatus(eq(EVENT_ID), any(UpdateEventStatusRequest.class)))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("Forbidden"));

        mockMvc.perform(patch("/api/v1/events/{id}/status", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"Closed\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("POST /api/v1/events/{id}/personnel - 200 OK on valid personnel assignment")
    void assignPersonnelSuccess() throws Exception {
        EventPersonnelResponse p = new EventPersonnelResponse(
                EVENT_ID, "MEM_1", "Nguyễn Văn A", EventRole.HeadOfOrganizer, false, Instant.now());
        when(eventService.assignPersonnel(eq(EVENT_ID), any(AssignPersonnelRequest.class)))
                .thenReturn(List.of(p));

        String payload = """
                {
                    "personnel": [
                        {
                            "memberId": "MEM_1",
                            "role": "HeadOfOrganizer"
                        }
                    ]
                }
                """;

        mockMvc.perform(post("/api/v1/events/{id}/personnel", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].memberId").value("MEM_1"))
                .andExpect(jsonPath("$.data[0].eventRole").value("HeadOfOrganizer"));
    }

    @Test
    @DisplayName("POST /api/v1/events/{id}/personnel - 400 Bad Request on empty personnel list")
    void assignPersonnelEmptyList() throws Exception {
        mockMvc.perform(post("/api/v1/events/{id}/personnel", EVENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"personnel\": []}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("GET /api/v1/events/{id}/notifications - 200 OK with notifications list")
    void getEventNotificationsSuccess() throws Exception {
        EventNotificationResponse notif = new EventNotificationResponse(
                "NTF_001", EVENT_ID, "Thông báo mở đăng ký", "Nội dung mở đăng ký", Instant.now(), "ACC_1"
        );
        when(eventService.getEventNotifications(EVENT_ID)).thenReturn(List.of(notif));

        mockMvc.perform(get("/api/v1/events/{id}/notifications", EVENT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].notificationId").value("NTF_001"))
                .andExpect(jsonPath("$.data[0].title").value("Thông báo mở đăng ký"));

        verify(eventService).getEventNotifications(EVENT_ID);
    }

    @Test
    @DisplayName("GET /api/events/{id}/transparency-report - 200 OK returns read-only transparency report")
    void getTransparencyReportSuccess() throws Exception {
        EventTransparencyReportResponse.ActualExpenseItem item =
                new EventTransparencyReportResponse.ActualExpenseItem(
                        "STL_01", "ADV_01", "TSK_01", "Đặt cỗ",
                        "MEM_01", "Nguyễn Văn A",
                        new BigDecimal("10000000.00"),
                        new BigDecimal("9500000.00"),
                        new BigDecimal("-500000.00"),
                        "Settled", "Hóa đơn đầy đủ", "https://storage.test/bill.png",
                        Instant.parse("2026-04-21T10:00:00Z")
                );

        EventTransparencyReportResponse response = new EventTransparencyReportResponse(
                EVENT_ID, "Giỗ Tổ 2026", "CLAN_1", EventStatus.Closed,
                Instant.parse("2026-04-20T08:00:00Z"), "Từ đường họ Nguyễn",
                new BigDecimal("20000000.00"), Instant.parse("2026-04-22T09:00:00Z"),
                true, true,
                new BigDecimal("15000000.00"), new BigDecimal("5000000.00"), new BigDecimal("10000000.00"), 5,
                new BigDecimal("4000000.00"), 2,
                new BigDecimal("19000000.00"),
                new BigDecimal("9500000.00"), 1,
                BigDecimal.ZERO, 0,
                new BigDecimal("5500000.00"), "SURPLUS",
                new BigDecimal("9500000.00"), "SURPLUS",
                true, false,
                List.of(item),
                Instant.now()
        );
        when(eventService.getTransparencyReport(EVENT_ID)).thenReturn(response);

        mockMvc.perform(get("/api/events/{id}/transparency-report", EVENT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(EVENT_ID))
                .andExpect(jsonPath("$.data.readOnly").value(true))
                .andExpect(jsonPath("$.data.totalCashContribution").value(15000000.00))
                .andExpect(jsonPath("$.data.totalInKindConvertedValue").value(4000000.00))
                .andExpect(jsonPath("$.data.totalActualExpense").value(9500000.00))
                .andExpect(jsonPath("$.data.surplusOrDeficit").value(5500000.00))
                .andExpect(jsonPath("$.data.balanceStatus").value("SURPLUS"))
                .andExpect(jsonPath("$.data.actualExpenses[0].settlementVoucherId").value("STL_01"));

        mockMvc.perform(get("/api/v1/events/{id}/transparency-report", EVENT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.readOnly").value(true));
    }

    @Test
    @DisplayName("GET /api/events/{id}/transparency-report - 404 Not Found when event missing")
    void getTransparencyReportNotFound() throws Exception {
        when(eventService.getTransparencyReport("MISSING"))
                .thenThrow(new ResourceNotFoundException("Không tìm thấy sự kiện"));

        mockMvc.perform(get("/api/events/{id}/transparency-report", "MISSING"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
    }
    @Test
    @DisplayName("export: transparency report is served as an attachment with the format's MIME type")
    void exportsTransparencyReport() throws Exception {
        byte[] bytes = {0x50, 0x4B, 0x03, 0x04};
        when(eventService.getTransparencyReport("EVT_1")).thenReturn(null);
        when(eventTransparencyExportService.export(isNull(), eq("xlsx"))).thenReturn(
                new com.familyfund.core.export.ExportFile(bytes, "bao-cao-minh-bach-thu-chi-20261205-0110.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        mockMvc.perform(get("/api/v1/events/EVT_1/transparency-report/export"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string(
                        "Content-Disposition",
                        "attachment; filename=\"bao-cao-minh-bach-thu-chi-20261205-0110.xlsx\""))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(bytes));
    }

    @Test
    @DisplayName("export: the format parameter is forwarded (pdf alias path included)")
    void exportsTransparencyReportAsPdf() throws Exception {
        when(eventService.getTransparencyReport("EVT_1")).thenReturn(null);
        when(eventTransparencyExportService.export(isNull(), eq("pdf"))).thenReturn(
                new com.familyfund.core.export.ExportFile(new byte[]{1}, "f.pdf", "application/pdf"));

        mockMvc.perform(get("/api/v1/events/EVT_1/transparency/export").param("format", "pdf"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentType("application/pdf"));
    }
}
