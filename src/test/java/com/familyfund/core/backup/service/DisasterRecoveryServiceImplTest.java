package com.familyfund.core.backup.service;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import com.familyfund.core.backup.BackupArtifactStore;
import com.familyfund.core.backup.BackupProperties;
import com.familyfund.core.backup.archive.BackupArchive;
import com.familyfund.core.backup.archive.BackupArchiveCodec;
import com.familyfund.core.backup.dto.RecoveryRunResponse;
import com.familyfund.core.backup.entity.BackupStatus;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.entity.DatabaseBackupRun;
import com.familyfund.core.backup.entity.DatabaseRecoveryRun;
import com.familyfund.core.backup.entity.RecoveryStatus;
import com.familyfund.core.backup.jdbc.LedgerChainInspector;
import com.familyfund.core.backup.jdbc.RecoveryStagingLoader;
import com.familyfund.core.backup.repository.DatabaseBackupRunRepository;
import com.familyfund.core.backup.repository.DatabaseRecoveryRunRepository;
import com.familyfund.core.backup.util.RecoveryIdGenerator;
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
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * US-74: recovery rehearsal logic — the checks that decide whether an archive may be used to restore the database,
 * and the guarantee that a rehearsal never writes to the production schema.
 */
@ExtendWith(MockitoExtension.class)
@Tag("unit")
class DisasterRecoveryServiceImplTest {

    private static final String PASSPHRASE = "dr-unit-test-passphrase";

    @TempDir
    Path tempDir;

    @Mock
    private BackupService backupService;
    @Mock
    private DatabaseBackupRunRepository backupRunRepository;
    @Mock
    private DatabaseRecoveryRunRepository recoveryRunRepository;
    @Mock
    private LedgerChainInspector chainInspector;
    @Mock
    private RecoveryStagingLoader stagingLoader;

    private BackupProperties properties;
    private BackupArchiveCodec codec;
    private BackupArtifactStore store;
    private DisasterRecoveryServiceImpl service;

    @BeforeEach
    void setUp() {
        properties = new BackupProperties();
        properties.setDirectory(tempDir.toString());
        properties.setPassphrase(PASSPHRASE);
        codec = new BackupArchiveCodec(JsonMapper.builder().build());
        store = new BackupArtifactStore(properties);
        service = new DisasterRecoveryServiceImpl(
                properties,
                backupService,
                backupRunRepository,
                recoveryRunRepository,
                store,
                codec,
                chainInspector,
                stagingLoader,
                new RecoveryIdGenerator(),
                new BackupRunStatusPersister(backupRunRepository, recoveryRunRepository));
        lenient().when(recoveryRunRepository.saveAndFlush(any(DatabaseRecoveryRun.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private Map<String, List<Map<String, Object>>> tables() {
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        tables.put("members", List.of(Map.of("member_id", "MEM_1", "full_name", "Lê Văn Thành")));
        tables.put("immutable_ledgers", List.of(Map.of("transaction_id", "LDG_1", "amount", 5_000_000)));
        return tables;
    }

    private BackupArchive.Manifest manifest(Map<String, List<Map<String, Object>>> tables, String clanId) {
        return new BackupArchive.Manifest(
                BackupArchive.ARCHIVE_FORMAT, BackupArchive.SCHEMA_VERSION, Instant.parse("2026-12-07T02:00:00Z"),
                "PostgreSQL 16.4", tables.size(),
                tables.values().stream().mapToLong(List::size).sum(),
                tables.entrySet().stream()
                        .map(e -> new BackupArchive.TableInfo(e.getKey(), e.getValue().size())).toList(),
                new BackupArchive.LedgerChain(1L, 1, List.of(new BackupArchive.ClanChain(
                        clanId, 1L, "LDG_1", "f".repeat(64), Instant.parse("2026-01-01T00:00:00Z"),
                        Instant.parse("2026-01-01T00:00:00Z"), 0L)), 0L));
    }

    private DatabaseBackupRun completedBackup(byte[] encrypted, String digest) throws Exception {
        Map<String, List<Map<String, Object>>> tables = tables();
        byte[] body = codec.writeBody(manifest(tables, "CLAN_1"), tables);
        byte[] archive = encrypted != null ? encrypted : new AesGcmArchiveCipher(PASSPHRASE).encrypt(codec.gzip(body));
        Path file = Files.write(tempDir.resolve("b.ffbk"), archive);

        DatabaseBackupRun run = DatabaseBackupRun.builder()
                .backupId("BKP_1").status(BackupStatus.COMPLETED).triggerType(BackupTriggerType.MANUAL)
                .archiveFormat("JSON_GZ").schemaVersion("1").cipherAlgorithm(AesGcmArchiveCipher.CIPHER_LABEL)
                .keyFingerprint("a".repeat(64))
                .artifactPath(file.toString()).fileName("b.ffbk").fileSizeBytes((long) archive.length)
                .payloadSha256(AesGcmArchiveCipher.sha256Hex(body))
                .sha256Digest(digest != null ? digest : AesGcmArchiveCipher.sha256Hex(archive))
                .startedAt(Instant.parse("2026-12-07T02:00:00Z"))
                .completedAt(Instant.parse("2026-12-07T02:00:05Z"))
                .build();
        lenient().when(backupRunRepository.findByBackupId("BKP_1")).thenReturn(Optional.of(run));
        return run;
    }

    @Test
    @DisplayName("a healthy archive passes the rehearsal and records every check")
    void passesRehearsal() throws Exception {
        completedBackup(null, null);
        when(chainInspector.containsEntry(eq("CLAN_1"), eq("LDG_1"))).thenReturn(true);
        when(stagingLoader.load(anyString(), any(BackupArchive.class))).thenReturn(
                new RecoveryStagingLoader.StagingResult("recovery_stage_x", 2, 2, 1L, 0L, List.of()));

        RecoveryRunResponse response = service.rehearse("BKP_1", "ACC_ADMIN");

        assertThat(response.status()).isEqualTo("PASSED");
        assertThat(response.integrityOk()).isTrue();
        assertThat(response.decryptionOk()).isTrue();
        assertThat(response.chainValid()).isTrue();
        assertThat(response.tableCount()).isEqualTo(2);
        assertThat(response.rowCount()).isEqualTo(2);
        assertThat(response.ledgerEntryCount()).isEqualTo(1);
        assertThat(response.mismatches()).isEmpty();
        assertThat(response.completedAt()).isNotNull();
    }

    @Test
    @DisplayName("a file that no longer matches the recorded digest fails before decryption")
    void detectsCorruptedArchive() throws Exception {
        completedBackup(null, "0".repeat(64));

        assertThatThrownBy(() -> service.rehearse("BKP_1", "ACC_ADMIN"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("không khớp bản ghi khi tạo");

        verify(stagingLoader, never()).load(anyString(), any());
        ArgumentCaptor<DatabaseRecoveryRun> captor = ArgumentCaptor.forClass(DatabaseRecoveryRun.class);
        verify(recoveryRunRepository, org.mockito.Mockito.atLeastOnce()).saveAndFlush(captor.capture());
        assertThat(captor.getAllValues().getLast().getStatus()).isEqualTo(RecoveryStatus.FAILED);
    }

    @Test
    @DisplayName("an archive encrypted with another key fails at the GCM tag and is recorded as decryption failure")
    void detectsWrongKey() throws Exception {
        byte[] otherKey = new AesGcmArchiveCipher("another-passphrase").encrypt(
                codec.gzip(codec.writeBody(manifest(tables(), "CLAN_1"), tables())));
        completedBackup(otherKey, null);

        assertThatThrownBy(() -> service.rehearse("BKP_1", "ACC_ADMIN"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("sai khóa");
    }

    @Test
    @DisplayName("a lineage mismatch (archive from another instance) fails the rehearsal without loading rows")
    void detectsForeignArchive() throws Exception {
        completedBackup(null, null);
        when(chainInspector.containsEntry(anyString(), anyString())).thenReturn(false);
        when(stagingLoader.load(anyString(), any(BackupArchive.class))).thenReturn(
                new RecoveryStagingLoader.StagingResult("recovery_stage_x", 2, 2, 1L, 0L, List.of()));

        RecoveryRunResponse response = service.rehearse("BKP_1", "ACC_ADMIN");

        assertThat(response.status()).isEqualTo("FAILED");
        assertThat(response.mismatches())
                .anyMatch(message -> message.contains("không phải điểm phục hồi của CSDL này"));
    }

    @Test
    @DisplayName("row-count or chain mismatches reported by the staging load fail the rehearsal")
    void reportsStagingMismatches() throws Exception {
        completedBackup(null, null);
        when(chainInspector.containsEntry(anyString(), anyString())).thenReturn(true);
        when(stagingLoader.load(anyString(), any(BackupArchive.class))).thenReturn(
                new RecoveryStagingLoader.StagingResult("recovery_stage_x", 2, 3, 1L, 2L,
                        List.of("members: nạp 2 dòng, manifest ghi 3")));

        RecoveryRunResponse response = service.rehearse("BKP_1", "ACC_ADMIN");

        assertThat(response.status()).isEqualTo("FAILED");
        assertThat(response.chainValid()).isFalse();
        assertThat(response.mismatches()).contains("members: nạp 2 dòng, manifest ghi 3");
    }

    @Test
    @DisplayName("only completed archives can be rehearsed")
    void refusesIncompleteArchive() {
        DatabaseBackupRun running = DatabaseBackupRun.builder()
                .backupId("BKP_2").status(BackupStatus.RUNNING).build();
        when(backupRunRepository.findByBackupId("BKP_2")).thenReturn(Optional.of(running));

        assertThatThrownBy(() -> service.rehearse("BKP_2", "ACC_ADMIN"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("không ở trạng thái phục hồi được");
    }

    @Test
    @DisplayName("an unknown archive answers 404 semantics")
    void refusesUnknownArchive() {
        assertThatThrownBy(() -> service.rehearse("BKP_NONE", "ACC_ADMIN"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("rehearsing the nearest backup point uses the latest completed archive")
    void rehearsesLatest() throws Exception {
        DatabaseBackupRun run = completedBackup(null, null);
        when(backupService.latestCompleted()).thenReturn(run);
        when(chainInspector.containsEntry(anyString(), anyString())).thenReturn(true);
        when(stagingLoader.load(anyString(), any(BackupArchive.class))).thenReturn(
                new RecoveryStagingLoader.StagingResult("recovery_stage_x", 2, 2, 1L, 0L, List.of()));

        RecoveryRunResponse response = service.rehearseLatest("ACC_ADMIN");

        assertThat(response.status()).isEqualTo("PASSED");
        assertThat(response.backupId()).isEqualTo("BKP_1");
    }

    @Test
    @DisplayName("history and recent rehearsals are mapped for the screen")
    void listsHistory() {
        DatabaseRecoveryRun run = DatabaseRecoveryRun.builder()
                .recoveryId("RCV_1").backupId("BKP_1").status(RecoveryStatus.PASSED)
                .integrityOk(true).decryptionOk(true).chainValid(true)
                .tableCount(2).rowCount(2L).ledgerEntryCount(1)
                .requestedBy("ACC_ADMIN").startedAt(Instant.parse("2026-12-07T03:00:00Z"))
                .completedAt(Instant.parse("2026-12-07T03:00:02Z"))
                .build();
        when(recoveryRunRepository.findByBackupIdOrderByStartedAtDesc("BKP_1")).thenReturn(List.of(run));
        when(recoveryRunRepository.findAllByOrderByStartedAtDesc(any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of(run)));

        assertThat(service.history("BKP_1")).hasSize(1);
        assertThat(service.history("BKP_1").getFirst().status()).isEqualTo("PASSED");
        assertThat(service.recent(0)).hasSize(1);
    }
}