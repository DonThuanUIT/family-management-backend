package com.familyfund.core.backup.controller;

import com.familyfund.core.audit.annotation.Audited;
import com.familyfund.core.audit.model.AuditAction;
import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.backup.dto.BackupArtifact;
import com.familyfund.core.backup.dto.BackupOverviewResponse;
import com.familyfund.core.backup.dto.BackupPageResponse;
import com.familyfund.core.backup.dto.BackupRunResponse;
import com.familyfund.core.backup.dto.RecoveryRunResponse;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.service.BackupService;
import com.familyfund.core.backup.service.DisasterRecoveryService;
import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.security.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Administration of database backups and disaster recovery (US-74).
 *
 * <p>Everything here is instance-level (all clans, whole database), so it is restricted to {@code ROLE_ADMIN}:
 * backups contain every clan's financial history, and a recovery rehearsal touches storage rather than one
 * tenant's data.</p>
 */
@RestController
@RequestMapping({"/api/v1/admin/backups", "/api/admin/backups"})
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class BackupAdminController {

    private final BackupService backupService;
    private final DisasterRecoveryService disasterRecoveryService;
    private final CurrentUserProvider currentUserProvider;

    /**
     * Header card: is encryption configured, when did the last run happen, when is the next one, how long are
     * archives kept.
     */
    @GetMapping("/overview")
    public ResponseEntity<ApiResponse<BackupOverviewResponse>> overview() {
        return ResponseEntity.ok(ApiResponse.success(
                backupService.overview(),
                "Lấy tình trạng sao lưu thành công"));
    }

    /**
     * History of archives, newest first.
     */
    @GetMapping
    public ResponseEntity<ApiResponse<BackupPageResponse>> list(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success(
                backupService.list(page, size),
                "Lấy lịch sử sao lưu thành công"));
    }

    /**
     * "Nút tạo sao lưu thủ công": captures an archive now and returns it once the file is sealed and hashed.
     */
    @PostMapping
    public ResponseEntity<ApiResponse<BackupRunResponse>> create() {
        BackupRunResponse response = backupService.capture(
                BackupTriggerType.MANUAL, currentAccountId(), "sao lưu thủ công");
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response, "Tạo bản sao lưu thành công"));
    }

    @GetMapping("/{backupId}")
    public ResponseEntity<ApiResponse<BackupRunResponse>> get(@PathVariable String backupId) {
        return ResponseEntity.ok(ApiResponse.success(
                backupService.get(backupId),
                "Lấy chi tiết bản sao lưu thành công"));
    }

    /**
     * "Tải file backup mã hóa": the encrypted archive exactly as stored (AES-256-GCM, `.ffbk`).
     */
    @GetMapping("/{backupId}/download")
    @Audited(action = AuditAction.DOWNLOAD, entityType = AuditEntityType.BACKUP, entityId = "#backupId", description = "Tải file sao lưu CSDL mã hóa AES-256-GCM")
    public ResponseEntity<byte[]> download(@PathVariable String backupId) {
        BackupArtifact artifact = backupService.download(backupId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, artifact.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + artifact.fileName() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Backup-SHA256", artifact.sha256Digest())
                .body(artifact.content());
    }

    /**
     * "Nút phục hồi an toàn": rehearses the archive in a throwaway schema and re-verifies the ledger hash chain.
     */
    @PostMapping("/{backupId}/restore")
    @Audited(action = AuditAction.RESTORE, entityType = AuditEntityType.BACKUP, entityId = "#backupId", description = "Diễn tập/phục hồi dữ liệu từ bản sao lưu CSDL")
    public ResponseEntity<ApiResponse<RecoveryRunResponse>> restore(@PathVariable String backupId) {
        RecoveryRunResponse response = disasterRecoveryService.rehearse(
                backupId, currentAccountId());
        return ResponseEntity.ok(ApiResponse.success(
                response,
                response.status().equals("PASSED")
                        ? "Phục hồi thử thành công: bản sao lưu nạp đủ dữ liệu và chuỗi hash Sổ cái toàn vẹn"
                        : "Phục hồi thử thất bại: xem chi tiết sai lệch trong kết quả"));
    }

    /**
     * Rehearsal of the nearest backup point — the action behind "phục hồi về điểm sao lưu gần nhất".
     */
    @PostMapping("/restore-latest")
    @Audited(action = AuditAction.RESTORE, entityType = AuditEntityType.BACKUP, entityId = "'LATEST'", description = "Phục hồi về điểm sao lưu CSDL gần nhất")
    public ResponseEntity<ApiResponse<RecoveryRunResponse>> restoreLatest() {
        RecoveryRunResponse response = disasterRecoveryService.rehearseLatest(
                currentAccountId());
        return ResponseEntity.ok(ApiResponse.success(
                response,
                response.status().equals("PASSED")
                        ? "Phục hồi thử điểm sao lưu gần nhất thành công"
                        : "Phục hồi thử điểm sao lưu gần nhất thất bại"));
    }

    /**
     * Rehearsals of one archive, newest first.
     */
    @GetMapping("/{backupId}/recoveries")
    public ResponseEntity<ApiResponse<List<RecoveryRunResponse>>> recoveries(@PathVariable String backupId) {
        return ResponseEntity.ok(ApiResponse.success(
                disasterRecoveryService.history(backupId),
                "Lấy lịch sử phục hồi thử thành công"));
    }

    /**
     * Recent rehearsals across all archives.
     */
    @GetMapping("/recoveries")
    public ResponseEntity<ApiResponse<List<RecoveryRunResponse>>> recentRecoveries(
            @RequestParam(defaultValue = "10") int limit) {
        return ResponseEntity.ok(ApiResponse.success(
                disasterRecoveryService.recent(limit),
                "Lấy lịch sử phục hồi thử thành công"));
    }

    /**
     * Account id of the administrator performing the action, taken from the access token.
     *
     * <p>Deliberately not {@code AccountAccess}: that port requires an active account **linked to a family member**,
     * which is right for clan-scoped business actions but wrong here — the system operator holding {@code ROLE_ADMIN}
     * may exist without a genealogy record, and must still be able to back up the database. The endpoints are
     * {@code ROLE_ADMIN}-only, so a missing id means an unauthenticated call that Spring Security already rejected;
     * {@code null} keeps the row honest instead of inventing an actor.</p>
     */
    private String currentAccountId() {
        return currentUserProvider.currentAccountId().orElse(null);
    }
}
