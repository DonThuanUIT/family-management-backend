package com.familyfund.core.backup.controller;

import com.familyfund.core.backup.dto.BackupArtifact;
import com.familyfund.core.backup.dto.BackupOverviewResponse;
import com.familyfund.core.backup.dto.BackupPageResponse;
import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.dto.RecoveryRunResponse;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.service.BackupService;
import com.familyfund.core.backup.service.DisasterRecoveryService;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.GlobalExceptionHandler;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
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

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * US-74: HTTP contract of the admin backup &amp; recovery screen.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class BackupAdminControllerTest {

    private static final String BASE = "/api/v1/admin/backups";

    private MockMvc mockMvc;

    @Mock
    private BackupService backupService;
    @Mock
    private DisasterRecoveryService disasterRecoveryService;
    @Mock
    private CurrentUserProvider currentUserProvider;

    @InjectMocks
    private BackupAdminController controller;

    @BeforeEach
    void setUp() {
        lenient().when(currentUserProvider.currentAccountId()).thenReturn(java.util.Optional.of("ACC_ADMIN"));
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private BackupRunResponse run(String status) {
        return new BackupRunResponse(
                "BKP_1", "MANUAL", status, "JSON_GZ", "AES-256-GCM", "a".repeat(64),
                "familyfund-backup-20261207-020000-BKP_1.ffbk", 4096L, 2048L, "9".repeat(64), "b".repeat(64),
                40, 1250L, 6, 2, Map.of("CLAN_1", "c".repeat(64)), true, 1200L, "ACC_ADMIN",
                null, Instant.parse("2026-12-07T02:00:00Z"), Instant.parse("2026-12-07T02:00:01Z"),
                "COMPLETED".equals(status));
    }

    private RecoveryRunResponse recovery(String status) {
        return new RecoveryRunResponse("RCV_1", "BKP_1", status, "recovery_stage_rcv1", true, true, true,
                40, 1250L, 6, List.of(), null, "ACC_ADMIN",
                Instant.parse("2026-12-07T03:00:00Z"), Instant.parse("2026-12-07T03:00:04Z"), 4000L);
    }

    @Test
    @DisplayName("GET /overview returns the header card")
    void returnsOverview() throws Exception {
        when(backupService.overview()).thenReturn(new BackupOverviewResponse(
                true, true, "0 0 2 * * MON", "Asia/Ho_Chi_Minh", Instant.parse("2026-12-14T02:00:00Z"),
                run("COMPLETED"), run("COMPLETED"), 5, 90, "D:/backups"));

        mockMvc.perform(get(BASE + "/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.encryptionConfigured").value(true))
                .andExpect(jsonPath("$.data.schedule").value("0 0 2 * * MON"))
                .andExpect(jsonPath("$.data.nextScheduledRunAt").exists())
                .andExpect(jsonPath("$.data.completedBackupCount").value(5))
                .andExpect(jsonPath("$.data.retentionDays").value(90))
                .andExpect(jsonPath("$.data.latestCompleted.backupId").value("BKP_1"));
    }

    @Test
    @DisplayName("GET / lists the history with paging")
    void listsHistory() throws Exception {
        when(backupService.list(1, 5)).thenReturn(
                new BackupPageResponse(List.of(run("COMPLETED")), 1, 5, 11L, 3));

        mockMvc.perform(get(BASE).param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].backupId").value("BKP_1"))
                .andExpect(jsonPath("$.data.items[0].triggerType").value("MANUAL"))
                .andExpect(jsonPath("$.data.items[0].ledgerEntryCount").value(6))
                .andExpect(jsonPath("$.data.totalItems").value(11))
                .andExpect(jsonPath("$.data.totalPages").value(3));

        verify(backupService).list(1, 5);
    }

    @Test
    @DisplayName("POST / captures an archive and answers 201")
    void createsBackup() throws Exception {
        when(backupService.capture(eq(BackupTriggerType.MANUAL), eq("ACC_ADMIN"), eq("sao lưu thủ công")))
                .thenReturn(run("COMPLETED"));

        mockMvc.perform(post(BASE))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.message").value("Tạo bản sao lưu thành công"))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.fileName").value("familyfund-backup-20261207-020000-BKP_1.ffbk"));
    }

    @Test
    @DisplayName("POST / without a configured key answers 400 with the configuration hint")
    void refusesUnconfiguredEncryption() throws Exception {
        when(backupService.capture(org.mockito.ArgumentMatchers.<BackupTriggerType>any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new BusinessRuleException(
                "Chưa cấu hình khóa mã hóa sao lưu (APP_BACKUP_PASSPHRASE)."));

        mockMvc.perform(post(BASE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("APP_BACKUP_PASSPHRASE")));
    }

    @Test
    @DisplayName("GET /{id} answers 404 for an unknown archive")
    void returnsNotFound() throws Exception {
        when(backupService.get("BKP_X")).thenThrow(new ResourceNotFoundException("Không tìm thấy bản sao lưu"));

        mockMvc.perform(get(BASE + "/BKP_X")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("GET /{id}/download serves the encrypted file as an attachment with its digest")
    void downloadsArchive() throws Exception {
        byte[] bytes = "FFBK-encrypted".getBytes();
        when(backupService.download("BKP_1")).thenReturn(new BackupArtifact(
                bytes, "familyfund-backup-20261207-020000-BKP_1.ffbk", "application/octet-stream", "d".repeat(64)));

        mockMvc.perform(get(BASE + "/BKP_1/download"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/octet-stream"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"familyfund-backup-20261207-020000-BKP_1.ffbk\""))
                .andExpect(header().string("X-Backup-SHA256", "d".repeat(64)))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().bytes(bytes));
    }

    @Test
    @DisplayName("POST /{id}/restore returns the rehearsal verdict and a matching message")
    void restoresArchive() throws Exception {
        when(disasterRecoveryService.rehearse(eq("BKP_1"), eq("ACC_ADMIN"))).thenReturn(recovery("PASSED"));

        mockMvc.perform(post(BASE + "/BKP_1/restore"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PASSED"))
                .andExpect(jsonPath("$.data.chainValid").value(true))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("chuỗi hash Sổ cái toàn vẹn")));
    }

    @Test
    @DisplayName("POST /{id}/restore reports a failed rehearsal without an error status")
    void reportsFailedRehearsal() throws Exception {
        when(disasterRecoveryService.rehearse(eq("BKP_1"), eq("ACC_ADMIN")))
                .thenReturn(new RecoveryRunResponse("RCV_2", "BKP_1", "FAILED", null, true, true, false,
                        2, 3L, 1, List.of("members: nạp 2 dòng, manifest ghi 3"), null, "ACC_ADMIN",
                        Instant.now(), Instant.now(), 900L));

        mockMvc.perform(post(BASE + "/BKP_1/restore"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.mismatches[0]").value("members: nạp 2 dòng, manifest ghi 3"))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("Phục hồi thử thất bại")));
    }

    @Test
    @DisplayName("POST /restore-latest rehearses the nearest backup point")
    void restoresLatest() throws Exception {
        when(disasterRecoveryService.rehearseLatest("ACC_ADMIN")).thenReturn(recovery("PASSED"));

        mockMvc.perform(post(BASE + "/restore-latest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.backupId").value("BKP_1"))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("điểm sao lưu gần nhất")));
    }

    @Test
    @DisplayName("GET /{id}/recoveries and GET /recoveries return rehearsal history")
    void listsRecoveries() throws Exception {
        when(disasterRecoveryService.history("BKP_1")).thenReturn(List.of(recovery("PASSED")));
        when(disasterRecoveryService.recent(anyInt())).thenReturn(List.of(recovery("PASSED")));

        mockMvc.perform(get(BASE + "/BKP_1/recoveries"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].recoveryId").value("RCV_1"));

        mockMvc.perform(get(BASE + "/recoveries").param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        verify(disasterRecoveryService).recent(3);
    }

    @Test
    @DisplayName("the endpoints are read/write only through the documented verbs")
    void rejectsUnsupportedVerb() throws Exception {
        mockMvc.perform(put(BASE + "/BKP_1")).andExpect(status().isMethodNotAllowed());
    }

    @Test
    @DisplayName("an authenticated call without a resolvable account id still records no actor instead of failing")
    void toleratesMissingSnapshot() throws Exception {
        when(currentUserProvider.currentAccountId()).thenReturn(java.util.Optional.empty());
        when(backupService.capture(eq(BackupTriggerType.MANUAL), isNull(), eq("sao lưu thủ công")))
                .thenReturn(run("COMPLETED"));

        mockMvc.perform(post(BASE)).andExpect(status().isCreated());
    }
}