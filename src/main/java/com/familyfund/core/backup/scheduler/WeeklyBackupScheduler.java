package com.familyfund.core.backup.scheduler;

import com.familyfund.core.backup.BackupProperties;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.service.BackupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Weekly encrypted backup of the whole database (US-74).
 *
 * <p>Runs Monday 02:00 Asia/Ho_Chi_Minh by default ({@code app.backup.schedule.cron}). The pass is skipped — with a
 * warning, not an exception — while another backup is running, when encryption is not configured, and when the
 * feature is switched off. A failure is logged and left as a FAILED row: the next week retries, and the admin
 * screen shows exactly which pass failed and why.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.backup.schedule.enabled", havingValue = "true", matchIfMissing = true)
public class WeeklyBackupScheduler {

    private final BackupService backupService;
    private final BackupProperties properties;

    @Scheduled(
            cron = "${app.backup.schedule.cron:0 0 2 * * MON}",
            zone = "${app.backup.schedule.zone:Asia/Ho_Chi_Minh}")
    public void captureWeeklyBackup() {
        if (!properties.isEncryptionConfigured()) {
            log.warn("US-74 weekly backup skipped: chưa cấu hình APP_BACKUP_PASSPHRASE");
            return;
        }

        try {
            var run = backupService.capture(BackupTriggerType.SCHEDULED, null, "cron hằng tuần");
            log.info("US-74 weekly backup {} finished with status {}", run.backupId(), run.status());
        } catch (com.familyfund.core.exception.BusinessRuleException ex) {
            // another backup already running, or a configuration problem: not an error worth a stack trace
            log.warn("US-74 weekly backup skipped: {}", ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("US-74 weekly backup failed; the failure is recorded in database_backup_runs", ex);
        }
    }
}