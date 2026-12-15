package com.familyfund.core.backup.service;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import com.familyfund.core.backup.BackupArtifactStore;
import com.familyfund.core.backup.BackupProperties;
import com.familyfund.core.backup.archive.BackupArchive;
import com.familyfund.core.backup.archive.BackupArchiveCodec;
import com.familyfund.core.backup.dto.BackupArtifact;
import com.familyfund.core.backup.dto.BackupPageResponse;
import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.entity.BackupStatus;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.entity.DatabaseBackupRun;
import com.familyfund.core.backup.jdbc.DatabaseSnapshotReader;
import com.familyfund.core.backup.jdbc.LedgerChainInspector;
import com.familyfund.core.backup.repository.DatabaseBackupRunRepository;
import com.familyfund.core.backup.repository.DatabaseRecoveryRunRepository;
import com.familyfund.core.backup.util.BackupIdGenerator;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * US-74: capture/retention/download behaviour of {@link BackupServiceImpl}, with a real cipher, a real artifact store
 * on disk and a mocked database.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class BackupServiceImplTest {

    private static final String PASSPHRASE = "backup-unit-test-passphrase";

    @TempDir
    Path tempDir;

    @Mock
    private DatabaseBackupRunRepository backupRunRepository;
    @Mock
    private DatabaseRecoveryRunRepository recoveryRunRepository;
    @Mock
    private DatabaseSnapshotReader snapshotReader;
    @Mock
    private LedgerChainInspector chainInspector;

    private BackupProperties properties;
    private BackupServiceImpl service;

    @BeforeEach
    void setUp() {
        properties = new BackupProperties();
        properties.setDirectory(tempDir.toString());
        properties.setPassphrase(PASSPHRASE);
        properties.setRetention(Duration.ofDays(90));

        BackupArtifactStore store = new BackupArtifactStore(properties);
        BackupArchiveCodec codec = new BackupArchiveCodec(JsonMapper.builder().build());
        service = new BackupServiceImpl(
                properties,
                backupRunRepository,
                snapshotReader,
                chainInspector,
                codec,
                store,
                new BackupIdGenerator(),
                new BackupRunStatusPersister(backupRunRepository, recoveryRunRepository));
    }

    private void stubDatabase() {
        org.mockito.Mockito.lenient().when(snapshotReader.productName()).thenReturn("PostgreSQL 16.4");
        when(snapshotReader.readAll()).thenReturn(List.of(
                new DatabaseSnapshotReader.TableSnapshot("members", List.of(
                        Map.of("member_id", "MEM_1", "full_name", "Lê Văn Thành"),
                        Map.of("member_id", "MEM_2", "full_name", "Lê Thị Hoa"))),
                new DatabaseSnapshotReader.TableSnapshot("immutable_ledgers", List.of(
                        Map.of("transaction_id", "LDG_1", "amount", 5_000_000)))));
        org.mockito.Mockito.lenient().when(chainInspector.inspect()).thenReturn(new BackupArchive.LedgerChain(
                1L, 1,
                List.of(new BackupArchive.ClanChain("CLAN_1", 1L, "LDG_1", "b".repeat(64),
                        Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:00Z"), 0L)),
                0L));
        org.mockito.Mockito.lenient().when(chainInspector.headHashes(any())).thenReturn(Map.of("CLAN_1", "b".repeat(64)));
        org.mockito.Mockito.lenient().when(backupRunRepository.save(any(DatabaseBackupRun.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(backupRunRepository.saveAndFlush(any(DatabaseBackupRun.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        org.mockito.Mockito.lenient().when(backupRunRepository.findByStatusAndCompletedAtBefore(any(), any()))
                .thenReturn(List.of());
    }

    // ------------------------------------------------------------------ capture

    @Test
    @DisplayName("capture writes an encrypted archive and records size, digest, counts and chain head")
    void capturesArchive() throws Exception {
        stubDatabase();

        BackupRunResponse response = service.capture(BackupTriggerType.MANUAL, "ACC_1", "sao lưu thủ công");

        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.triggerType()).isEqualTo("MANUAL");
        assertThat(response.cipherAlgorithm()).isEqualTo(AesGcmArchiveCipher.CIPHER_LABEL);
        assertThat(response.tableCount()).isEqualTo(2);
        assertThat(response.rowCount()).isEqualTo(3);
        assertThat(response.ledgerEntryCount()).isEqualTo(1);
        assertThat(response.ledgerHeads()).containsEntry("CLAN_1", "b".repeat(64));
        assertThat(response.chainValid()).isTrue();
        assertThat(response.fileName()).endsWith(".ffbk");
        assertThat(response.downloadable()).isTrue();

        ArgumentCaptor<DatabaseBackupRun> captor = ArgumentCaptor.forClass(DatabaseBackupRun.class);
        verify(backupRunRepository, org.mockito.Mockito.atLeastOnce()).saveAndFlush(captor.capture());
        DatabaseBackupRun saved = captor.getAllValues().getLast();
        Path file = Path.of(saved.getArtifactPath());
        assertThat(Files.exists(file)).isTrue();
        assertThat(Files.size(file)).isEqualTo(saved.getFileSizeBytes());
        assertThat(AesGcmArchiveCipher.sha256Hex(Files.readAllBytes(file))).isEqualTo(saved.getSha256Digest());
        assertThat(saved.getPayloadSizeBytes()).isLessThan(saved.getFileSizeBytes());
    }

    @Test
    @DisplayName("capture refuses to run without an encryption passphrase")
    void refusesWithoutPassphrase() {
        properties.setPassphrase("");

        assertThatThrownBy(() -> service.capture(BackupTriggerType.MANUAL, "ACC_1", "x"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("APP_BACKUP_PASSPHRASE");

        verify(snapshotReader, never()).readAll();
    }

    @Test
    @DisplayName("capture refuses to stack on top of a run that is still RUNNING")
    void refusesConcurrentCapture() {
        when(backupRunRepository.existsByStatus(BackupStatus.RUNNING)).thenReturn(true);

        assertThatThrownBy(() -> service.capture(BackupTriggerType.MANUAL, "ACC_1", "x"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Đang có một bản sao lưu chạy chưa xong");

        verify(snapshotReader, never()).readAll();
    }

    @Test
    @DisplayName("a failed capture leaves a FAILED row with the reason and no usable file")
    void recordsFailure() {
        when(backupRunRepository.existsByStatus(any())).thenReturn(false);
        when(backupRunRepository.saveAndFlush(any(DatabaseBackupRun.class))).thenAnswer(inv -> inv.getArgument(0));
        when(snapshotReader.readAll()).thenThrow(new IllegalStateException("connection reset"));

        assertThatThrownBy(() -> service.capture(BackupTriggerType.MANUAL, "ACC_1", "x"))
                .isInstanceOf(IllegalStateException.class);

        ArgumentCaptor<DatabaseBackupRun> captor = ArgumentCaptor.forClass(DatabaseBackupRun.class);
        verify(backupRunRepository, org.mockito.Mockito.atLeastOnce()).saveAndFlush(captor.capture());
        DatabaseBackupRun failed = captor.getAllValues().getLast();
        assertThat(failed.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(failed.getErrorMessage()).contains("connection reset");
        assertThat(failed.getCompletedAt()).isNotNull();
        assertThat(failed.getArtifactPath()).isNull();
    }

    @Test
    @DisplayName("an archive larger than the configured ceiling is rejected and its file removed")
    void enforcesMaxArtifactSize() {
        stubDatabase();
        properties.setMaxArtifactBytes(10L);

        assertThatThrownBy(() -> service.capture(BackupTriggerType.MANUAL, "ACC_1", "x"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("vượt quá giới hạn");

        assertThat(tempDir.toFile().listFiles((dir, name) -> name.endsWith(".ffbk"))).isEmpty();
    }

    // ------------------------------------------------------------------ retention

    @Test
    @DisplayName("retention purges expired archives, keeps the row and its reason")
    void purgesExpiredArchives() throws Exception {
        Path file = Files.writeString(tempDir.resolve("old.ffbk"), "encrypted");
        DatabaseBackupRun expired = DatabaseBackupRun.builder()
                .backupId("BKP_OLD").status(BackupStatus.COMPLETED)
                .artifactPath(file.toString()).fileName("old.ffbk")
                .completedAt(Instant.now().minus(Duration.ofDays(120)))
                .startedAt(Instant.now().minus(Duration.ofDays(120)))
                .triggerType(BackupTriggerType.SCHEDULED).archiveFormat("JSON_GZ").schemaVersion("1")
                .cipherAlgorithm(AesGcmArchiveCipher.CIPHER_LABEL).keyFingerprint("a".repeat(64))
                .build();
        when(backupRunRepository.findByStatusAndCompletedAtBefore(eq(BackupStatus.COMPLETED), any()))
                .thenReturn(List.of(expired));
        when(backupRunRepository.save(any(DatabaseBackupRun.class))).thenAnswer(inv -> inv.getArgument(0));

        int purged = service.purgeExpired(Instant.now());

        assertThat(purged).isEqualTo(1);
        assertThat(Files.exists(file)).isFalse();
        assertThat(expired.getStatus()).isEqualTo(BackupStatus.PURGED);
        assertThat(expired.getArtifactPath()).isNull();
        assertThat(expired.getErrorMessage()).contains("Hết thời gian lưu giữ");
    }

    // ------------------------------------------------------------------ download

    @Test
    @DisplayName("download returns the encrypted bytes and their digest")
    void downloadsArchive() throws Exception {
        Path file = Files.writeString(tempDir.resolve("a.ffbk"), "ciphertext-bytes");
        String digest = AesGcmArchiveCipher.sha256Hex(Files.readAllBytes(file));
        DatabaseBackupRun run = completedRun(file, digest);
        when(backupRunRepository.findByBackupId("BKP_1")).thenReturn(Optional.of(run));

        BackupArtifact artifact = service.download("BKP_1");

        assertThat(artifact.content()).isEqualTo("ciphertext-bytes".getBytes());
        assertThat(artifact.sha256Digest()).isEqualTo(digest);
        assertThat(artifact.fileName()).isEqualTo("a.ffbk");
        assertThat(artifact.contentType()).isEqualTo("application/octet-stream");
    }

    @Test
    @DisplayName("download refuses an archive whose file no longer matches the recorded digest")
    void detectsCorruptedFile() throws Exception {
        Path file = Files.writeString(tempDir.resolve("a.ffbk"), "ciphertext-bytes");
        DatabaseBackupRun run = completedRun(file, "c".repeat(64));
        when(backupRunRepository.findByBackupId("BKP_1")).thenReturn(Optional.of(run));

        assertThatThrownBy(() -> service.download("BKP_1"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("không khớp SHA-256");
    }

    @Test
    @DisplayName("download refuses an archive that is not COMPLETED and an unknown id")
    void refusesUnavailableArchives() {
        DatabaseBackupRun failed = DatabaseBackupRun.builder()
                .backupId("BKP_2").status(BackupStatus.FAILED).build();
        when(backupRunRepository.findByBackupId("BKP_2")).thenReturn(Optional.of(failed));

        assertThatThrownBy(() -> service.download("BKP_2"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("không ở trạng thái tải xuống được");

        assertThatThrownBy(() -> service.download("BKP_MISSING"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ------------------------------------------------------------------ listing / overview

    @Test
    @DisplayName("history is returned newest first with the page metadata the screen needs")
    void listsHistory() {
        DatabaseBackupRun run = DatabaseBackupRun.builder()
                .backupId("BKP_1").status(BackupStatus.COMPLETED).triggerType(BackupTriggerType.SCHEDULED)
                .startedAt(Instant.parse("2026-12-07T02:00:00Z")).fileName("a.ffbk")
                .artifactPath(tempDir.resolve("a.ffbk").toString())
                .build();
        when(backupRunRepository.findAllByOrderByStartedAtDesc(any())).thenReturn(
                new org.springframework.data.domain.PageImpl<>(List.of(run),
                        org.springframework.data.domain.PageRequest.of(0, 20), 1));

        BackupPageResponse page = service.list(0, 500);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().getFirst().backupId()).isEqualTo("BKP_1");
        assertThat(page.totalItems()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(20);
    }

    @Test
    @DisplayName("overview reports configuration, the latest archive and the next scheduled run")
    void reportsOverview() {
        DatabaseBackupRun latest = completedRun(tempDir.resolve("a.ffbk"), "d".repeat(64));
        when(backupRunRepository.findLatestCompleted(any())).thenReturn(List.of(latest));
        when(backupRunRepository.findFirstByOrderByStartedAtDesc()).thenReturn(Optional.of(latest));
        when(backupRunRepository.countByStatus(BackupStatus.COMPLETED)).thenReturn(3L);

        var overview = service.overview();

        assertThat(overview.encryptionConfigured()).isTrue();
        assertThat(overview.schedulerEnabled()).isTrue();
        assertThat(overview.schedule()).isEqualTo("0 0 2 * * MON");
        assertThat(overview.nextScheduledRunAt()).isNotNull();
        assertThat(overview.completedBackupCount()).isEqualTo(3);
        assertThat(overview.retentionDays()).isEqualTo(90);
        assertThat(overview.latestCompleted().backupId()).isEqualTo("BKP_1");
        assertThat(overview.directory()).isEqualTo(tempDir.toString());
    }

    @Test
    @DisplayName("overview tolerates an instance that has never been backed up")
    void reportsOverviewWithoutHistory() {
        when(backupRunRepository.findLatestCompleted(any())).thenReturn(List.of());
        when(backupRunRepository.findFirstByOrderByStartedAtDesc()).thenReturn(Optional.empty());
        when(backupRunRepository.countByStatus(BackupStatus.COMPLETED)).thenReturn(0L);

        var overview = service.overview();

        assertThat(overview.latestCompleted()).isNull();
        assertThat(overview.latestRun()).isNull();
        assertThat(overview.completedBackupCount()).isZero();
    }

    @Test
    @DisplayName("latestCompleted fails with 404 semantics when there is nothing to restore")
    void latestCompletedRequiresHistory() {
        when(backupRunRepository.findLatestCompleted(any())).thenReturn(List.of());

        assertThatThrownBy(() -> service.latestCompleted())
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Chưa có bản sao lưu nào hoàn tất");
    }

    @Test
    @DisplayName("transaction boundaries: REQUIRES_NEW on failure persistence and REPEATABLE_READ on snapshot")
    void verifiesTransactionAnnotations() throws Exception {
        var markBackupTx = BackupRunStatusPersister.class
                .getMethod("markBackupFailedRequiresNew", DatabaseBackupRun.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        var markRecoveryTx = BackupRunStatusPersister.class
                .getMethod("markRecoveryFailedRequiresNew", com.familyfund.core.backup.entity.DatabaseRecoveryRun.class)
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        var readAllTx = DatabaseSnapshotReader.class
                .getMethod("readAll")
                .getAnnotation(org.springframework.transaction.annotation.Transactional.class);

        assertThat(markBackupTx).isNotNull();
        assertThat(markBackupTx.propagation())
                .isEqualTo(org.springframework.transaction.annotation.Propagation.REQUIRES_NEW);
        assertThat(markRecoveryTx).isNotNull();
        assertThat(markRecoveryTx.propagation())
                .isEqualTo(org.springframework.transaction.annotation.Propagation.REQUIRES_NEW);
        assertThat(readAllTx).isNotNull();
        assertThat(readAllTx.readOnly()).isTrue();
        assertThat(readAllTx.isolation())
                .isEqualTo(org.springframework.transaction.annotation.Isolation.REPEATABLE_READ);
    }

    private DatabaseBackupRun completedRun(Path file, String digest) {
        return DatabaseBackupRun.builder()
                .backupId("BKP_1")
                .status(BackupStatus.COMPLETED)
                .triggerType(BackupTriggerType.MANUAL)
                .archiveFormat("JSON_GZ")
                .schemaVersion("1")
                .cipherAlgorithm(AesGcmArchiveCipher.CIPHER_LABEL)
                .keyFingerprint("e".repeat(64))
                .artifactPath(file.toString())
                .fileName(file.getFileName().toString())
                .fileSizeBytes(16L)
                .sha256Digest(digest)
                .startedAt(Instant.parse("2026-12-07T02:00:00Z"))
                .completedAt(Instant.parse("2026-12-07T02:00:03Z"))
                .build();
    }
}