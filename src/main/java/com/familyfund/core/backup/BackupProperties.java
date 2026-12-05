package com.familyfund.core.backup;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * US-74 configuration: automated weekly backup + disaster-recovery rehearsal.
 *
 * <p>{@code passphrase} has no default on purpose. A hard-coded fallback key would encrypt production archives
 * with a value in the public repository, so a blank passphrase disables the scheduler and makes the manual
 * endpoints answer 400 with an explicit message (see {@link BackupProperties#isEncryptionConfigured()}).</p>
 */
@Component
@ConfigurationProperties("app.backup")
@Getter
@Setter
public class BackupProperties {

    /** Directory where encrypted archive files are written (created on demand). */
    private String directory = "./backups";

    /** Passphrase used to derive the AES-256 key. Supplied through APP_BACKUP_PASSPHRASE; never committed. */
    private String passphrase = "";

    /** Retention of archive files; older completed backups are purged by the weekly job. */
    private Duration retention = Duration.ofDays(90);

    /** Upper bound on a single archive kept on disk, to keep the weekly job from filling the disk silently. */
    private long maxArtifactBytes = 512L * 1024 * 1024;

    private final Schedule schedule = new Schedule();
    private final Recovery recovery = new Recovery();

    /**
     * True when a passphrase is configured. Without it the feature answers "chưa cấu hình khóa" instead of
     * writing an unencrypted archive.
     */
    public boolean isEncryptionConfigured() {
        return passphrase != null && !passphrase.isBlank();
    }

    @Getter
    @Setter
    public static class Schedule {
        /** Weekly job switch. */
        private boolean enabled = true;
        /** Cron expression, default Monday 02:00 (zone below). */
        private String cron = "0 0 2 * * MON";
        /** Time zone of the cron expression. */
        private String zone = "Asia/Ho_Chi_Minh";
    }

    @Getter
    @Setter
    public static class Recovery {
        /** Prune staging schemas left behind by an interrupted rehearsal older than this. */
        private Duration staleStagingAge = Duration.ofHours(6);
        /** Also rehearse the freshly created archive (proves the key, not just the file, is usable). */
        private boolean verifyAfterScheduledBackup = true;
    }
}