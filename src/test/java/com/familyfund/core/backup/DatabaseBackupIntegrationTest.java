package com.familyfund.core.backup;

import com.familyfund.core.backup.dto.BackupArtifact;
import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.entity.BackupStatus;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.entity.DatabaseBackupRun;
import com.familyfund.core.backup.jdbc.DatabaseSnapshotReader;
import com.familyfund.core.backup.jdbc.LedgerChainInspector;
import com.familyfund.core.backup.repository.DatabaseBackupRunRepository;
import com.familyfund.core.backup.service.BackupService;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.tenant.TenantContext;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * US-74 end-to-end over PostgreSQL: capture a real archive of the whole database, decrypt it with the configured key,
 * and check that the manifest, the row counts and the ledger hash chain recorded inside agree with the live database.
 *
 * <p>Runs inside a rolled-back transaction, so the seeded rows below never reach the shared dev database; the archive
 * file is written to a temporary directory and deleted afterwards.</p>
 */
@SpringBootTest
@Transactional
@Tag("integration")
class DatabaseBackupIntegrationTest {

    private static final String CLAN = "CLAN_74_IT";
    private static final String ACCOUNT = "ACC_74_IT";
    private static final String PASSPHRASE = "integration-backup-passphrase";

    private static Path backupDir;

    @Autowired
    private BackupService backupService;
    @Autowired
    private DatabaseSnapshotReader snapshotReader;
    @Autowired
    private LedgerChainInspector chainInspector;
    @Autowired
    private DatabaseBackupRunRepository backupRunRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private tools.jackson.databind.ObjectMapper objectMapper;

    @DynamicPropertySource
    static void backupProperties(DynamicPropertyRegistry registry) throws IOException {
        backupDir = Files.createTempDirectory("us74-backups");
        registry.add("app.backup.directory", () -> backupDir.toString());
        registry.add("app.backup.passphrase", () -> PASSPHRASE);
    }

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        entityManager.createNativeQuery(
                        "INSERT INTO clans (clan_id, clan_name) VALUES (:id, :name) ON CONFLICT DO NOTHING")
                .setParameter("id", CLAN).setParameter("name", "Dòng họ US-74").executeUpdate();
        entityManager.createNativeQuery("""
                        INSERT INTO user_accounts (account_id, phone_number, password_hash, account_status)
                        VALUES (:id, '0999074001', '{noop}it', 'Active') ON CONFLICT DO NOTHING
                        """)
                .setParameter("id", ACCOUNT).executeUpdate();
        entityManager.flush();
    }

    @AfterEach
    void cleanup() throws IOException {
        TenantContext.clear();
        if (backupDir != null && Files.exists(backupDir)) {
            try (var walk = Files.walk(backupDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // best effort: the temp directory is outside the repository
                    }
                });
            }
        }
    }

    private void insertLedgerEntry(String transactionId, String type, String amount, String balance,
                                   String createdAt) {
        entityManager.createNativeQuery("""
                        INSERT INTO immutable_ledgers (transaction_id, clan_id, transaction_type, amount,
                                                       running_balance, description, created_by_account_id,
                                                       approved_by_account_id, created_at)
                        VALUES (:id, :clan, :type, :amount, :balance, :description, :account, :account, :createdAt)
                        """)
                .setParameter("id", transactionId)
                .setParameter("clan", CLAN)
                .setParameter("type", type)
                .setParameter("amount", new BigDecimal(amount))
                .setParameter("balance", new BigDecimal(balance))
                .setParameter("description", "Bút toán US-74 " + transactionId)
                .setParameter("account", ACCOUNT)
                .setParameter("createdAt", java.sql.Timestamp.from(Instant.parse(createdAt)))
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
    }

    // ------------------------------------------------------------------ capture

    @Test
    @DisplayName("a capture covers every table, writes an encrypted file and records the real row counts")
    void capturesEveryTable() throws Exception {
        insertLedgerEntry("LDG_74_1", "SurplusTransfer", "3000000.00", "3000000.00", "2026-06-01T02:00:00Z");

        BackupRunResponse response = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");

        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.tableCount()).isEqualTo(snapshotReader.listTables().size());
        assertThat(response.tableCount()).isGreaterThan(30);
        assertThat(response.rowCount()).isPositive();
        assertThat(response.ledgerEntryCount()).isGreaterThanOrEqualTo(1);
        assertThat(response.chainValid()).isTrue();
        assertThat(response.ledgerHeads()).containsKey(CLAN);
        assertThat(response.keyFingerprint()).isEqualTo(AesGcmArchiveCipher.fingerprint(PASSPHRASE));
        assertThat(response.fileName()).endsWith(".ffbk");

        Path artifact = backupDir.resolve(response.fileName());
        assertThat(Files.exists(artifact)).isTrue();
        assertThat(Files.size(artifact)).isEqualTo(response.fileSizeBytes());
        assertThat(AesGcmArchiveCipher.sha256Hex(Files.readAllBytes(artifact)))
                .isEqualTo(response.sha256Digest());

        // the file on disk is really encrypted: neither the gzip magic nor any table name is readable
        String raw = new String(Files.readAllBytes(artifact), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(raw).doesNotContain("immutable_ledgers").doesNotContain("members");
        assertThat(new String(Files.readAllBytes(artifact), 0, 4, java.nio.charset.StandardCharsets.US_ASCII))
                .isEqualTo("FFBK");
    }

    @Test
    @DisplayName("the archive decrypts to a manifest that matches the live ledger chain and row counts")
    void archiveContentMatchesDatabase() throws Exception {
        insertLedgerEntry("LDG_74_1", "SurplusTransfer", "1000000.00", "1000000.00", "2026-05-01T02:00:00Z");
        insertLedgerEntry("LDG_74_2", "CommonFundDisbursement", "-400000.00", "600000.00", "2026-06-01T02:00:00Z");

        BackupRunResponse response = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");

        BackupArtifact artifact = backupService.download(response.backupId());
        var cipher = new AesGcmArchiveCipher(PASSPHRASE);
        var codec = new com.familyfund.core.backup.archive.BackupArchiveCodec(objectMapper);
        var archive = codec.readBody(codec.gunzip(cipher.decrypt(artifact.content())));

        assertThat(archive.manifest().tableCount()).isEqualTo(response.tableCount());
        assertThat(archive.manifest().rowCount()).isEqualTo(response.rowCount());
        assertThat(archive.tables()).containsKeys("members", "immutable_ledgers", "clans", "events");

        var clanChain = archive.manifest().ledger().clans().stream()
                .filter(chain -> chain.clanId().equals(CLAN))
                .findFirst()
                .orElseThrow();
        var liveChain = chainInspector.inspectClan(CLAN);
        assertThat(clanChain.entryCount()).isEqualTo(2L);
        assertThat(clanChain.headHash()).isEqualTo(liveChain.headHash());
        assertThat(clanChain.brokenLinks()).isZero();
        assertThat(archive.manifest().ledger().valid()).isTrue();

        List<Long> amounts = archive.tables().get("immutable_ledgers").stream()
                .map(row -> ((Number) row.get("amount")).longValue())
                .toList();
        assertThat(amounts).contains(1000000L, -400000L);
    }

    @Test
    @DisplayName("the snapshot reader covers PostgreSQL types used across the schema")
    void readsTypesFaithfully() {
        List<DatabaseSnapshotReader.TableSnapshot> snapshots = snapshotReader.readAll();

        DatabaseSnapshotReader.TableSnapshot accounts = snapshots.stream()
                .filter(snapshot -> snapshot.name().equals("user_accounts"))
                .findFirst()
                .orElseThrow();
        assertThat(accounts.rows()).isNotEmpty();
        assertThat(accounts.rows().getFirst()).containsKey("phone_number");

        DatabaseSnapshotReader.TableSnapshot clans = snapshots.stream()
                .filter(snapshot -> snapshot.name().equals("clans"))
                .findFirst()
                .orElseThrow();
        assertThat(clans.rows()).anySatisfy(row -> assertThat(row.get("clan_id")).isEqualTo(CLAN));

        assertThat(snapshots).noneMatch(snapshot ->
                snapshot.name().equals("database_backup_runs") || snapshot.name().equals("flyway_schema_history"));
    }

    // ------------------------------------------------------------------ guards

    @Test
    @DisplayName("a second capture while one is RUNNING is refused")
    void refusesConcurrentCapture() {
        backupRunRepository.saveAndFlush(DatabaseBackupRun.builder()
                .backupId("BKP_RUNNING").triggerType(BackupTriggerType.SCHEDULED).status(BackupStatus.RUNNING)
                .archiveFormat("JSON_GZ").schemaVersion("1").cipherAlgorithm(AesGcmArchiveCipher.CIPHER_LABEL)
                .keyFingerprint("a".repeat(64)).startedAt(Instant.now()).build());

        assertThatThrownBy(() -> backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test"))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Đang có một bản sao lưu chạy chưa xong");
    }

    @Test
    @DisplayName("history and overview read back what the capture wrote")
    void listsAndDescribesBackups() {
        BackupRunResponse capture = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");

        var page = backupService.list(0, 10);
        assertThat(page.items()).extracting(BackupRunResponse::backupId).contains(capture.backupId());

        var overview = backupService.overview();
        assertThat(overview.encryptionConfigured()).isTrue();
        assertThat(overview.latestCompleted()).isNotNull();
        assertThat(overview.directory()).isEqualTo(backupDir.toString());
        assertThat(overview.nextScheduledRunAt()).isNull(); // scheduler disabled by test properties

        var detail = backupService.get(capture.backupId());
        assertThat(detail.sha256Digest()).isEqualTo(capture.sha256Digest());
        assertThat(detail.triggerType()).isEqualTo("MANUAL");
        assertThat(detail.requestedBy()).isEqualTo(ACCOUNT);
    }
}