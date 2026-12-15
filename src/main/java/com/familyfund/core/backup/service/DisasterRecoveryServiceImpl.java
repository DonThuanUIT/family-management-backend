package com.familyfund.core.backup.service;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import com.familyfund.core.backup.BackupArtifactStore;
import com.familyfund.core.backup.BackupProperties;
import com.familyfund.core.backup.archive.BackupArchive;
import com.familyfund.core.backup.archive.BackupArchiveCodec;
import com.familyfund.core.backup.dto.RecoveryRunResponse;
import com.familyfund.core.backup.entity.DatabaseBackupRun;
import com.familyfund.core.backup.entity.DatabaseRecoveryRun;
import com.familyfund.core.backup.entity.RecoveryStatus;
import com.familyfund.core.backup.jdbc.LedgerChainInspector;
import com.familyfund.core.backup.jdbc.RecoveryStagingLoader;
import com.familyfund.core.backup.repository.DatabaseRecoveryRunRepository;
import com.familyfund.core.backup.util.RecoveryIdGenerator;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies archives end to end by rehearsing them in a throwaway schema (US-74).
 *
 * <p>Checks, in order, and each recorded on the run row so an operator can see exactly where a bad archive failed:</p>
 * <ol>
 *   <li><b>integrity</b> — the SHA-256 of the file matches the digest recorded when it was created;</li>
 *   <li><b>decryption</b> — the AES-256-GCM tag authenticates (wrong key or edited file fails here);</li>
 *   <li><b>format</b> — gzip + JSON parse, manifest version supported, plaintext digest matches the row;</li>
 *   <li><b>lineage</b> — the live chain still contains the archived head of every clan, i.e. the archive is a
 *       point on this database's history and not a foreign one;</li>
 *   <li><b>reload</b> — every table reloads into the staging schema with the row count the manifest promised;</li>
 *   <li><b>chain</b> — the reloaded ledger's hash links are intact inside the staging schema.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DisasterRecoveryServiceImpl implements DisasterRecoveryService {

    private static final int MAX_ERROR_LENGTH = 1000;

    private final BackupProperties properties;
    private final BackupService backupService;
    private final com.familyfund.core.backup.repository.DatabaseBackupRunRepository backupRunRepository;
    private final DatabaseRecoveryRunRepository recoveryRunRepository;
    private final BackupArtifactStore artifactStore;
    private final BackupArchiveCodec archiveCodec;
    private final LedgerChainInspector chainInspector;
    private final RecoveryStagingLoader stagingLoader;
    private final RecoveryIdGenerator idGenerator;
    private final BackupRunStatusPersister statusPersister;

    @Override
    public RecoveryRunResponse rehearse(String backupId, String requestedBy) {
        backupService.requireEncryptionConfigured();

        DatabaseBackupRun backup = backupRunRepository.findByBackupId(backupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bản sao lưu: " + backupId));
        if (!backup.isDownloadable()) {
            throw new BusinessRuleException("Bản sao lưu " + backupId + " không ở trạng thái phục hồi được ("
                    + backup.getStatus() + ")");
        }

        Instant startedAt = Instant.now();
        DatabaseRecoveryRun run = DatabaseRecoveryRun.builder()
                .recoveryId(idGenerator.generate())
                .backupId(backupId)
                .status(RecoveryStatus.RUNNING)
                .integrityOk(false)
                .decryptionOk(false)
                .chainValid(false)
                .requestedBy(requestedBy)
                .startedAt(startedAt)
                .build();
        statusPersister.saveRecoveryRun(run);

        try {
            return verify(backup, run, startedAt);
        } catch (RuntimeException ex) {
            run.setStatus(RecoveryStatus.FAILED);
            run.setErrorMessage(truncate(ex.getMessage()));
            run.setCompletedAt(Instant.now());
            run.setDurationMs(Duration.between(startedAt, run.getCompletedAt()).toMillis());
            persistRecoveryFailure(run);
            log.error("US-74 recovery rehearsal {} for backup {} FAILED: {}", run.getRecoveryId(), backupId,
                    ex.getMessage(), ex);
            throw ex;
        }
    }

    @Override
    public RecoveryRunResponse rehearseLatest(String requestedBy) {
        return rehearse(backupService.latestCompleted().getBackupId(), requestedBy);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RecoveryRunResponse> history(String backupId) {
        return recoveryRunRepository.findByBackupIdOrderByStartedAtDesc(backupId).stream()
                .map(RecoveryRunResponse::from)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<RecoveryRunResponse> recent(int limit) {
        int effective = limit <= 0 ? 10 : Math.min(limit, 50);
        return recoveryRunRepository.findAllByOrderByStartedAtDesc(PageRequest.of(0, effective))
                .getContent().stream()
                .map(RecoveryRunResponse::from)
                .toList();
    }

    // ------------------------------------------------------------------ internals

    private RecoveryRunResponse verify(DatabaseBackupRun backup, DatabaseRecoveryRun run, Instant startedAt) {
        List<String> mismatches = new ArrayList<>();

        byte[] encrypted = artifactStore.read(backup.getArtifactPath());
        String digest = AesGcmArchiveCipher.sha256Hex(encrypted);
        if (backup.getSha256Digest() != null && !backup.getSha256Digest().equals(digest)) {
            throw new AesGcmArchiveCipher.BackupException(
                    "SHA-256 của tệp sao lưu không khớp bản ghi khi tạo: tệp đã bị hỏng hoặc bị thay thế");
        }
        run.setIntegrityOk(true);

        byte[] compressed = new AesGcmArchiveCipher(properties.getPassphrase()).decrypt(encrypted);
        run.setDecryptionOk(true);

        byte[] body = archiveCodec.gunzip(compressed);
        String payloadDigest = AesGcmArchiveCipher.sha256Hex(body);
        if (backup.getPayloadSha256() != null && !backup.getPayloadSha256().equals(payloadDigest)) {
            throw new AesGcmArchiveCipher.BackupException(
                    "SHA-256 của nội dung sau giải mã không khớp bản ghi khi tạo: nội dung đã bị sửa đổi");
        }
        BackupArchive archive = archiveCodec.readBody(body);

        if (archive.manifest().ledger() != null) {
            for (BackupArchive.ClanChain clan : archive.manifest().ledger().clans()) {
                if (!chainInspector.containsEntry(clan.clanId(), clan.headTransactionId())) {
                    mismatches.add("dòng họ " + clan.clanId() + ": đầu chuỗi của bản sao lưu ("
                            + clan.headTransactionId() + ") không còn trong sổ cái hiện tại — "
                            + "đây không phải điểm phục hồi của CSDL này");
                }
            }
        }

        RecoveryStagingLoader.StagingResult staged = stagingLoader.load(run.getRecoveryId(), archive);
        mismatches.addAll(staged.mismatches());

        run.setStagingSchema(staged.stagingSchema());
        run.setTableCount(staged.tablesLoaded());
        run.setRowCount(staged.rowsLoaded());
        run.setLedgerEntryCount((int) staged.ledgerEntryCount());
        run.setChainValid(staged.brokenLinks() == 0 && staged.passed());
        run.setMismatches(List.copyOf(mismatches));
        run.setStatus(mismatches.isEmpty() && staged.brokenLinks() == 0
                ? RecoveryStatus.PASSED
                : RecoveryStatus.FAILED);
        run.setCompletedAt(Instant.now());
        run.setDurationMs(Duration.between(startedAt, run.getCompletedAt()).toMillis());
        statusPersister.saveRecoveryRun(run);

        if (run.getStatus() == RecoveryStatus.PASSED) {
            log.info("US-74 recovery rehearsal {} PASSED for backup {} — {} table(s), {} row(s), {} ledger entr(ies)",
                    run.getRecoveryId(), backup.getBackupId(), staged.tablesLoaded(), staged.rowsLoaded(),
                    staged.ledgerEntryCount());
        } else {
            log.warn("US-74 recovery rehearsal {} for backup {} found {} mismatch(es): {}",
                    run.getRecoveryId(), backup.getBackupId(), mismatches.size(), mismatches);
        }
        return RecoveryRunResponse.from(run);
    }

    private void persistRecoveryFailure(DatabaseRecoveryRun run) {
        try {
            statusPersister.markRecoveryFailedRequiresNew(run);
        } catch (DataIntegrityViolationException fkEx) {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                statusPersister.markRecoveryFailedInCurrentTx(run);
            } else {
                throw fkEx;
            }
        }
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}