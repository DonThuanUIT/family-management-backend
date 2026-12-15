package com.familyfund.core.backup.service;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import com.familyfund.core.backup.BackupArtifactStore;
import com.familyfund.core.backup.BackupProperties;
import com.familyfund.core.backup.archive.BackupArchive;
import com.familyfund.core.backup.archive.BackupArchiveCodec;
import com.familyfund.core.backup.dto.BackupArtifact;
import com.familyfund.core.backup.dto.BackupOverviewResponse;
import com.familyfund.core.backup.dto.BackupPageResponse;
import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.entity.BackupStatus;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.entity.DatabaseBackupRun;
import com.familyfund.core.backup.jdbc.DatabaseSnapshotReader;
import com.familyfund.core.backup.jdbc.LedgerChainInspector;
import com.familyfund.core.backup.repository.DatabaseBackupRunRepository;
import com.familyfund.core.backup.util.BackupIdGenerator;
import com.familyfund.core.exception.BusinessRuleException;
import com.familyfund.core.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Captures, lists, serves and expires encrypted database archives (US-74).
 *
 * <p>The archive is produced in process — read every table over JDBC, gzip the JSON payload, seal it with
 * AES-256-GCM, hash the sealed bytes — and then written to {@link BackupProperties#getDirectory()}. Nothing is
 * logged about the passphrase; only its SHA-256 fingerprint is stored, so an operator can tell which key encrypted
 * a file without the key ever being recorded.</p>
 *
 * <p>A capture is recorded as a {@code RUNNING} row first, so a failed run leaves a visible row with its reason
 * instead of disappearing. The file write itself is outside the database transaction: a capture that fails after
 * the move leaves an orphan file, which the weekly retention pass cleans up on its next run.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BackupServiceImpl implements BackupService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_ERROR_LENGTH = 1000;

    private final BackupProperties properties;
    private final DatabaseBackupRunRepository backupRunRepository;
    private final DatabaseSnapshotReader snapshotReader;
    private final LedgerChainInspector chainInspector;
    private final BackupArchiveCodec archiveCodec;
    private final BackupArtifactStore artifactStore;
    private final BackupIdGenerator idGenerator;
    private final BackupRunStatusPersister statusPersister;

    @Override
    public BackupRunResponse capture(BackupTriggerType triggerType, String requestedBy, String auditScene) {
        requireEncryptionConfigured();

        if (backupRunRepository.existsByStatus(BackupStatus.RUNNING)) {
            throw new BusinessRuleException(
                    "Đang có một bản sao lưu chạy chưa xong; hãy đợi lượt hiện tại kết thúc rồi thử lại");
        }

        Instant startedAt = Instant.now();
        DatabaseBackupRun run = DatabaseBackupRun.builder()
                .backupId(idGenerator.generate())
                .triggerType(triggerType)
                .status(BackupStatus.RUNNING)
                .archiveFormat(BackupArchive.ARCHIVE_FORMAT)
                .schemaVersion(BackupArchive.SCHEMA_VERSION)
                .cipherAlgorithm(AesGcmArchiveCipher.CIPHER_LABEL)
                .keyFingerprint(AesGcmArchiveCipher.fingerprint(properties.getPassphrase()))
                .requestedBy(requestedBy)
                .startedAt(startedAt)
                .build();
        statusPersister.saveBackupRun(run);

        try {
            CapturedArchive captured = captureArchive(run.getBackupId(), startedAt);

            run.setStatus(BackupStatus.COMPLETED);
            run.setArtifactPath(captured.path().toString());
            run.setFileName(captured.fileName());
            run.setFileSizeBytes(captured.fileSize());
            run.setPayloadSizeBytes(captured.payloadSize());
            run.setPayloadSha256(captured.payloadSha256());
            run.setSha256Digest(captured.digest());
            run.setTableCount(captured.manifest().tableCount());
            run.setRowCount(captured.manifest().rowCount());
            run.setLedgerEntryCount((int) captured.manifest().ledger().entryCount());
            run.setLedgerClanCount(captured.manifest().ledger().clanCount());
            run.setLedgerHeads(chainInspector.headHashes(captured.manifest().ledger()));
            run.setChainValid(captured.manifest().ledger().valid());
            run.setCompletedAt(Instant.now());
            run.setDurationMs(java.time.Duration.between(startedAt, run.getCompletedAt()).toMillis());
            statusPersister.saveBackupRun(run);

            log.info("US-74 backup {} COMPLETED ({}) — {} table(s), {} row(s), {} ledger entr(ies), {} byte(s)",
                    run.getBackupId(), auditScene, run.getTableCount(), run.getRowCount(),
                    run.getLedgerEntryCount(), run.getFileSizeBytes());

            purgeExpired(Instant.now());
            return BackupRunResponse.from(run);
        } catch (RuntimeException ex) {
            markFailed(run, ex);
            throw ex;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public BackupPageResponse list(int page, int size) {
        Page<DatabaseBackupRun> result = backupRunRepository.findAllByOrderByStartedAtDesc(
                PageRequest.of(Math.max(0, page), clampSize(size), Sort.by(Sort.Direction.DESC, "startedAt")));
        return new BackupPageResponse(
                result.getContent().stream().map(BackupRunResponse::from).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages());
    }

    @Override
    @Transactional(readOnly = true)
    public BackupRunResponse get(String backupId) {
        return BackupRunResponse.from(requireRun(backupId));
    }

    @Override
    @Transactional(readOnly = true)
    public BackupArtifact download(String backupId) {
        DatabaseBackupRun run = requireRun(backupId);
        if (!run.isDownloadable()) {
            throw new BusinessRuleException("Bản sao lưu " + backupId + " không ở trạng thái tải xuống được ("
                    + run.getStatus() + ")");
        }

        byte[] content = artifactStore.read(run.getArtifactPath());
        String digest = AesGcmArchiveCipher.sha256Hex(content);
        if (run.getSha256Digest() != null && !run.getSha256Digest().equals(digest)) {
            throw new BusinessRuleException("Tệp sao lưu trên đĩa không khớp SHA-256 đã ghi khi tạo: "
                    + "tệp đã bị hỏng hoặc bị thay thế");
        }

        return new BackupArtifact(content, run.getFileName(), BackupArtifact.CONTENT_TYPE, digest);
    }

    @Override
    @Transactional(readOnly = true)
    public BackupOverviewResponse overview() {
        Optional<DatabaseBackupRun> latestCompleted = Optional.ofNullable(latestCompletedOrNull());
        DatabaseBackupRun latestRun = backupRunRepository.findFirstByOrderByStartedAtDesc().orElse(null);

        return new BackupOverviewResponse(
                properties.isEncryptionConfigured(),
                properties.getSchedule().isEnabled(),
                properties.getSchedule().getCron(),
                properties.getSchedule().getZone(),
                nextScheduledRunAt(),
                latestCompleted.map(BackupRunResponse::from).orElse(null),
                latestRun == null ? null : BackupRunResponse.from(latestRun),
                backupRunRepository.countByStatus(BackupStatus.COMPLETED),
                (int) properties.getRetention().toDays(),
                artifactStore.directory().toString());
    }

    @Override
    @Transactional
    public int purgeExpired(Instant now) {
        Instant threshold = now.minus(properties.getRetention());
        List<DatabaseBackupRun> expired = backupRunRepository.findByStatusAndCompletedAtBefore(
                BackupStatus.COMPLETED, threshold);
        int purged = 0;
        for (DatabaseBackupRun run : expired) {
            if (run.getArtifactPath() != null) {
                artifactStore.delete(run.getArtifactPath());
            }
            run.setStatus(BackupStatus.PURGED);
            run.setArtifactPath(null);
            run.setErrorMessage("Hết thời gian lưu giữ " + properties.getRetention().toDays()
                    + " ngày — tệp đã được xoá, bản ghi giữ lại để đối soát");
            backupRunRepository.save(run);
            purged++;
        }
        if (purged > 0) {
            log.info("US-74 retention: removed {} archive(s) older than {} day(s)", purged,
                    properties.getRetention().toDays());
        }
        return purged;
    }

    @Override
    @Transactional(readOnly = true)
    public DatabaseBackupRun latestCompleted() {
        DatabaseBackupRun run = latestCompletedOrNull();
        if (run == null) {
            throw new ResourceNotFoundException("Chưa có bản sao lưu nào hoàn tất để phục hồi");
        }
        return run;
    }

    @Override
    public void requireEncryptionConfigured() {
        if (!properties.isEncryptionConfigured()) {
            throw new BusinessRuleException(
                    "Chưa cấu hình khóa mã hóa sao lưu (APP_BACKUP_PASSPHRASE). "
                            + "Hệ thống từ chối tạo bản sao lưu không mã hóa.");
        }
    }

    // ------------------------------------------------------------------ internals

    private CapturedArchive captureArchive(String backupId, Instant startedAt) {
        List<DatabaseSnapshotReader.TableSnapshot> snapshots = snapshotReader.readAll();
        BackupArchive.LedgerChain chain = chainInspector.inspect();

        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        List<BackupArchive.TableInfo> tableInfos = new java.util.ArrayList<>(snapshots.size());
        long rowCount = 0L;
        for (DatabaseSnapshotReader.TableSnapshot snapshot : snapshots) {
            tables.put(snapshot.name(), snapshot.rows());
            tableInfos.add(new BackupArchive.TableInfo(snapshot.name(), snapshot.rows().size()));
            rowCount += snapshot.rows().size();
        }

        BackupArchive.Manifest manifest = new BackupArchive.Manifest(
                BackupArchive.ARCHIVE_FORMAT,
                BackupArchive.SCHEMA_VERSION,
                startedAt,
                snapshotReader.productName(),
                tables.size(),
                rowCount,
                List.copyOf(tableInfos),
                chain);

        byte[] body = archiveCodec.writeBody(manifest, tables);
        String payloadSha256 = AesGcmArchiveCipher.sha256Hex(body);
        byte[] compressed = archiveCodec.gzip(body);
        byte[] encrypted = new AesGcmArchiveCipher(properties.getPassphrase()).encrypt(compressed);

        String fileName = artifactStore.fileName(backupId, startedAt);
        Path path = artifactStore.write(fileName, encrypted);

        if (encrypted.length > properties.getMaxArtifactBytes()) {
            artifactStore.delete(path.toString());
            throw new AesGcmArchiveCipher.BackupException("Bản sao lưu vượt quá giới hạn "
                    + properties.getMaxArtifactBytes() + " byte; hãy tăng app.backup.max-artifact-bytes");
        }

        return new CapturedArchive(path, fileName, manifest, encrypted.length, compressed.length,
                payloadSha256, AesGcmArchiveCipher.sha256Hex(encrypted));
    }

    private void markFailed(DatabaseBackupRun run, RuntimeException ex) {
        run.setStatus(BackupStatus.FAILED);
        run.setCompletedAt(Instant.now());
        run.setDurationMs(java.time.Duration.between(run.getStartedAt(), run.getCompletedAt()).toMillis());
        run.setErrorMessage(truncate(ex.getMessage()));
        persistBackupFailure(run);
        log.error("US-74 backup {} FAILED: {}", run.getBackupId(), ex.getMessage(), ex);
    }

    private void persistBackupFailure(DatabaseBackupRun run) {
        try {
            statusPersister.markBackupFailedRequiresNew(run);
        } catch (DataIntegrityViolationException fkEx) {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                statusPersister.markBackupFailedInCurrentTx(run);
            } else {
                throw fkEx;
            }
        }
    }

    private DatabaseBackupRun requireRun(String backupId) {
        return backupRunRepository.findByBackupId(backupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bản sao lưu: " + backupId));
    }

    private DatabaseBackupRun latestCompletedOrNull() {
        List<DatabaseBackupRun> latest = backupRunRepository.findLatestCompleted(PageRequest.of(0, 1));
        return latest.isEmpty() ? null : latest.getFirst();
    }

    private Instant nextScheduledRunAt() {
        if (!properties.getSchedule().isEnabled()) {
            return null;
        }
        try {
            var expression = org.springframework.scheduling.support.CronExpression.parse(
                    properties.getSchedule().getCron());
            ZonedDateTime next = expression.next(ZonedDateTime.now(ZoneId.of(properties.getSchedule().getZone())));
            return next == null ? null : next.toInstant();
        } catch (IllegalArgumentException ex) {
            log.warn("US-74: biểu thức cron không hợp lệ '{}'", properties.getSchedule().getCron());
            return null;
        }
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    private record CapturedArchive(
            Path path,
            String fileName,
            BackupArchive.Manifest manifest,
            long fileSize,
            long payloadSize,
            String payloadSha256,
            String digest
    ) {
    }
}