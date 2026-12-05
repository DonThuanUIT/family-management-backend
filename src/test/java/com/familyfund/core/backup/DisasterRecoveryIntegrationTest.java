package com.familyfund.core.backup;

import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.dto.RecoveryRunResponse;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.jdbc.LedgerChainInspector;
import com.familyfund.core.backup.repository.DatabaseBackupRunRepository;
import com.familyfund.core.backup.service.BackupService;
import com.familyfund.core.backup.service.DisasterRecoveryService;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * US-74 disaster-recovery rehearsal against real PostgreSQL.
 *
 * <p>Proves the two properties the user story asks for: the nearest backup point really reloads (every table, every
 * row, chain intact), and the rehearsal cannot damage the live ledger — the staging schema is separate, is dropped
 * afterwards, and the production hash chain is byte-identical before and after.</p>
 */
@SpringBootTest
@Transactional
@Tag("integration")
class DisasterRecoveryIntegrationTest {

    private static final String CLAN = "CLAN_74_DR";
    private static final String ACCOUNT = "ACC_74_DR";
    private static final String PASSPHRASE = "dr-integration-passphrase";

    private static Path backupDir;

    @Autowired
    private BackupService backupService;
    @Autowired
    private DisasterRecoveryService disasterRecoveryService;
    @Autowired
    private LedgerChainInspector chainInspector;
    @Autowired
    private DatabaseBackupRunRepository backupRunRepository;
    @Autowired
    private EntityManager entityManager;

    @DynamicPropertySource
    static void backupProperties(DynamicPropertyRegistry registry) throws IOException {
        backupDir = Files.createTempDirectory("us74-dr-backups");
        registry.add("app.backup.directory", () -> backupDir.toString());
        registry.add("app.backup.passphrase", () -> PASSPHRASE);
    }

    @BeforeEach
    void seed() {
        TenantContext.setClanId(CLAN);
        entityManager.createNativeQuery(
                        "INSERT INTO clans (clan_id, clan_name) VALUES (:id, :name) ON CONFLICT DO NOTHING")
                .setParameter("id", CLAN).setParameter("name", "Dòng họ DR US-74").executeUpdate();
        entityManager.createNativeQuery("""
                        INSERT INTO user_accounts (account_id, phone_number, password_hash, account_status)
                        VALUES (:id, '0999074002', '{noop}it', 'Active') ON CONFLICT DO NOTHING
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
                        // temp directory outside the repository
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
                .setParameter("description", "Bút toán DR " + transactionId)
                .setParameter("account", ACCOUNT)
                .setParameter("createdAt", java.sql.Timestamp.from(Instant.parse(createdAt)))
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
    }

    private long stagingSchemaCount() {
        return ((Number) entityManager.createNativeQuery(
                        "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name LIKE 'recovery_stage_%'")
                .getSingleResult()).longValue();
    }

    // ------------------------------------------------------------------ the rehearsal

    @Test
    @DisplayName("the nearest backup point reloads completely and its hash chain verifies")
    void rehearsesLatestBackup() {
        insertLedgerEntry("LDG_DR_1", "SurplusTransfer", "2500000.00", "2500000.00", "2026-04-01T02:00:00Z");
        insertLedgerEntry("LDG_DR_2", "CommonFundDisbursement", "-500000.00", "2000000.00", "2026-05-01T02:00:00Z");

        BackupRunResponse backup = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");
        RecoveryRunResponse rehearsal = disasterRecoveryService.rehearseLatest(ACCOUNT);

        assertThat(rehearsal.status()).isEqualTo("PASSED");
        assertThat(rehearsal.backupId()).isEqualTo(backup.backupId());
        assertThat(rehearsal.integrityOk()).isTrue();
        assertThat(rehearsal.decryptionOk()).isTrue();
        assertThat(rehearsal.chainValid()).isTrue();
        assertThat(rehearsal.mismatches()).isEmpty();
        assertThat(rehearsal.tableCount()).isEqualTo(backup.tableCount());
        assertThat(rehearsal.rowCount()).isEqualTo(backup.rowCount());
        assertThat(rehearsal.ledgerEntryCount()).isEqualTo(backup.ledgerEntryCount());
        assertThat(rehearsal.stagingSchema()).startsWith("recovery_stage_");
        assertThat(rehearsal.durationMs()).isNotNull();
    }

    @Test
    @DisplayName("the rehearsal leaves no staging schema behind and does not touch the live ledger")
    void rehearsalIsReadOnlyOnProduction() {
        insertLedgerEntry("LDG_DR_1", "SurplusTransfer", "1000000.00", "1000000.00", "2026-04-01T02:00:00Z");
        BackupRunResponse backup = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");

        var before = chainInspector.inspectClan(CLAN);
        long ledgerRowsBefore = ((Number) entityManager.createNativeQuery(
                "SELECT COUNT(*) FROM immutable_ledgers").getSingleResult()).longValue();
        long memberRowsBefore = ((Number) entityManager.createNativeQuery(
                "SELECT COUNT(*) FROM members").getSingleResult()).longValue();
        assertThat(stagingSchemaCount()).isZero();

        RecoveryRunResponse rehearsal = disasterRecoveryService.rehearse(backup.backupId(), ACCOUNT);

        var after = chainInspector.inspectClan(CLAN);
        long ledgerRowsAfter = ((Number) entityManager.createNativeQuery(
                "SELECT COUNT(*) FROM immutable_ledgers").getSingleResult()).longValue();
        long memberRowsAfter = ((Number) entityManager.createNativeQuery(
                "SELECT COUNT(*) FROM members").getSingleResult()).longValue();

        assertThat(rehearsal.status()).isEqualTo("PASSED");
        assertThat(after.headHash()).isEqualTo(before.headHash());
        assertThat(after.entryCount()).isEqualTo(before.entryCount());
        assertThat(after.brokenLinks()).isZero();
        assertThat(ledgerRowsAfter).isEqualTo(ledgerRowsBefore);
        assertThat(memberRowsAfter).isEqualTo(memberRowsBefore);
        assertThat(stagingSchemaCount()).isZero();
    }

    @Test
    @DisplayName("a rehearsal of a newer archive still sees the ledger chain intact (it only reads)")
    void rehearsalKeepsChainValidAfterNewEntries() {
        insertLedgerEntry("LDG_DR_1", "SurplusTransfer", "700000.00", "700000.00", "2026-03-01T02:00:00Z");
        BackupRunResponse backup = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");

        // the database keeps living after the archive was taken
        insertLedgerEntry("LDG_DR_2", "SurplusTransfer", "300000.00", "1000000.00", "2026-03-02T02:00:00Z");

        RecoveryRunResponse rehearsal = disasterRecoveryService.rehearse(backup.backupId(), ACCOUNT);

        assertThat(rehearsal.status()).isEqualTo("PASSED");
        assertThat(chainInspector.inspectClan(CLAN).brokenLinks()).isZero();
        assertThat(chainInspector.inspectClan(CLAN).entryCount()).isEqualTo(2L);
    }

    // ------------------------------------------------------------------ failure paths

    @Test
    @DisplayName("a corrupted archive fails the rehearsal and is recorded as FAILED")
    void failsOnCorruptedArchive() throws Exception {
        BackupRunResponse backup = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");
        Path artifact = backupDir.resolve(backup.fileName());
        byte[] bytes = Files.readAllBytes(artifact);
        bytes[bytes.length - 20] ^= 0x5a;
        Files.write(artifact, bytes);

        assertThatThrownBy(() -> disasterRecoveryService.rehearse(backup.backupId(), ACCOUNT))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("SHA-256");

        RecoveryRunResponse lastRun = disasterRecoveryService.history(backup.backupId()).getFirst();
        assertThat(lastRun.status()).isEqualTo("FAILED");
        assertThat(lastRun.integrityOk()).isFalse();
        assertThat(lastRun.errorMessage()).isNotBlank();
        assertThat(stagingSchemaCount()).isZero();
    }

    @Test
    @DisplayName("a rehearsal is refused for an archive that is not COMPLETED and for an unknown id")
    void refusesUnavailableArchives() {
        assertThatThrownBy(() -> disasterRecoveryService.rehearse("BKP_MISSING_74", ACCOUNT))
                .isInstanceOf(ResourceNotFoundException.class);

        databaseBackupRunRepositoryInsertRunning();

        assertThatThrownBy(() -> disasterRecoveryService.rehearse("BKP_RUN_74", ACCOUNT))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("không ở trạng thái phục hồi được");
    }

    private void databaseBackupRunRepositoryInsertRunning() {
        backupRunRepository.saveAndFlush(com.familyfund.core.backup.entity.DatabaseBackupRun.builder()
                .backupId("BKP_RUN_74")
                .triggerType(BackupTriggerType.MANUAL)
                .status(com.familyfund.core.backup.entity.BackupStatus.RUNNING)
                .archiveFormat("JSON_GZ").schemaVersion("1")
                .cipherAlgorithm(AesGcmArchiveCipher.CIPHER_LABEL)
                .keyFingerprint("a".repeat(64))
                .startedAt(Instant.now())
                .build());
    }

    @Test
    @DisplayName("rehearsing with nothing to restore answers 404 semantics")
    void refusesWhenNoBackupExists() {
        backupRunRepository.deleteAll();

        assertThatThrownBy(() -> disasterRecoveryService.rehearseLatest(ACCOUNT))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Chưa có bản sao lưu nào hoàn tất");
    }

    @Test
    @DisplayName("history records every rehearsal of an archive, newest first")
    void recordsHistory() {
        BackupRunResponse backup = backupService.capture(BackupTriggerType.MANUAL, ACCOUNT, "test");

        disasterRecoveryService.rehearse(backup.backupId(), ACCOUNT);
        disasterRecoveryService.rehearse(backup.backupId(), ACCOUNT);

        var history = disasterRecoveryService.history(backup.backupId());
        assertThat(history).hasSize(2);
        assertThat(history).allSatisfy(run -> assertThat(run.status()).isEqualTo("PASSED"));
        assertThat(disasterRecoveryService.recent(5)).isNotEmpty();
    }
}