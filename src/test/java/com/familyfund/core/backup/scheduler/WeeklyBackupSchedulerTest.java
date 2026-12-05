package com.familyfund.core.backup.scheduler;

import com.familyfund.core.backup.BackupProperties;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.service.BackupService;
import com.familyfund.core.exception.BusinessRuleException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * US-74: the weekly job must never crash the scheduler thread and must never start a backup it cannot encrypt.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class WeeklyBackupSchedulerTest {

    @Mock
    private BackupService backupService;

    private BackupProperties properties;
    private WeeklyBackupScheduler scheduler;

    @BeforeEach
    void setUp() {
        properties = new BackupProperties();
        properties.setRetention(Duration.ofDays(90));
        scheduler = new WeeklyBackupScheduler(backupService, properties);
    }

    @Test
    @DisplayName("a configured passphrase runs one SCHEDULED capture with no requesting account")
    void runsScheduledCapture() {
        properties.setPassphrase("configured-passphrase");
        when(backupService.capture(BackupTriggerType.SCHEDULED, null, "cron hằng tuần"))
                .thenReturn(new com.familyfund.core.backup.dto.BackupRunResponse(
                        "BKP_1", "SCHEDULED", "COMPLETED", "JSON_GZ", "AES-256-GCM", "a".repeat(64),
                        "f.ffbk", 1L, 1L, "8".repeat(64), "b".repeat(64), 1, 1L, 0, 0, java.util.Map.of(), true, 5L,
                        null, null, java.time.Instant.now(), java.time.Instant.now(), true));

        scheduler.captureWeeklyBackup();

        verify(backupService).capture(BackupTriggerType.SCHEDULED, null, "cron hằng tuần");
    }

    @Test
    @DisplayName("no passphrase means no capture at all — never an unencrypted archive")
    void skipsWithoutPassphrase() {
        properties.setPassphrase("");

        scheduler.captureWeeklyBackup();

        verify(backupService, never()).capture(any(), any(), any());
    }

    @Test
    @DisplayName("a business rejection (another backup running) is swallowed and logged")
    void swallowsBusinessRejection() {
        properties.setPassphrase("configured-passphrase");
        when(backupService.capture(BackupTriggerType.SCHEDULED, null, "cron hằng tuần"))
                .thenThrow(new BusinessRuleException("Đang có một bản sao lưu chạy chưa xong"));

        assertThatCode(() -> scheduler.captureWeeklyBackup()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an unexpected failure is contained so the scheduler thread survives to next week")
    void containsUnexpectedFailure() {
        properties.setPassphrase("configured-passphrase");
        when(backupService.capture(BackupTriggerType.SCHEDULED, null, "cron hằng tuần"))
                .thenThrow(new IllegalStateException("disk full"));

        assertThatCode(() -> scheduler.captureWeeklyBackup()).doesNotThrowAnyException();
    }
}