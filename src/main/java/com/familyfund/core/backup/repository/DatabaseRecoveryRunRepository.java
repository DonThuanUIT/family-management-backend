package com.familyfund.core.backup.repository;

import com.familyfund.core.backup.entity.DatabaseRecoveryRun;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface DatabaseRecoveryRunRepository extends JpaRepository<DatabaseRecoveryRun, String> {

    Page<DatabaseRecoveryRun> findAllByOrderByStartedAtDesc(Pageable pageable);

    Page<DatabaseRecoveryRun> findByBackupIdOrderByStartedAtDesc(String backupId, Pageable pageable);

    List<DatabaseRecoveryRun> findByBackupIdOrderByStartedAtDesc(String backupId);

    List<DatabaseRecoveryRun> findByStatusOrderByStartedAtAsc(
            com.familyfund.core.backup.entity.RecoveryStatus status);
}