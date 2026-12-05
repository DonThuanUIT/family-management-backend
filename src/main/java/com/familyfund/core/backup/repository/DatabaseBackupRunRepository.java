package com.familyfund.core.backup.repository;

import com.familyfund.core.backup.entity.BackupStatus;
import com.familyfund.core.backup.entity.BackupTriggerType;
import com.familyfund.core.backup.entity.DatabaseBackupRun;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface DatabaseBackupRunRepository extends JpaRepository<DatabaseBackupRun, String> {

    Optional<DatabaseBackupRun> findByBackupId(String backupId);

    Page<DatabaseBackupRun> findAllByOrderByStartedAtDesc(Pageable pageable);

    Page<DatabaseBackupRun> findByStatusOrderByStartedAtDesc(BackupStatus status, Pageable pageable);

    Optional<DatabaseBackupRun> findFirstByOrderByStartedAtDesc();

    List<DatabaseBackupRun> findByStatusAndCompletedAtBefore(BackupStatus status, Instant threshold);

    /**
     * Latest successful archive. "Restore to the nearest backup point" always means this row.
     */
    @Query("""
            SELECT run FROM DatabaseBackupRun run
            WHERE run.status = com.familyfund.core.backup.entity.BackupStatus.COMPLETED
            ORDER BY run.completedAt DESC
            """)
    List<DatabaseBackupRun> findLatestCompleted(Pageable pageable);

    /**
     * True when a backup of the given trigger type is already running — used to keep the weekly cron from
     * stacking a second pass on top of a slow one.
     */
    boolean existsByStatus(BackupStatus status);

    boolean existsByStatusAndTriggerType(BackupStatus status, BackupTriggerType triggerType);

    long countByStatus(BackupStatus status);
}