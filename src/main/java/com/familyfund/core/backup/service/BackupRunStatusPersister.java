package com.familyfund.core.backup.service;

import com.familyfund.core.backup.entity.DatabaseBackupRun;
import com.familyfund.core.backup.entity.DatabaseRecoveryRun;
import com.familyfund.core.backup.repository.DatabaseBackupRunRepository;
import com.familyfund.core.backup.repository.DatabaseRecoveryRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists backup and recovery run lifecycle updates with explicit transaction boundaries (US-74).
 *
 * <p>Failure transitions use {@link Propagation#REQUIRES_NEW} so {@code FAILED} records survive even when the
 * enclosing operation fails and rolls back.</p>
 */
@Component
@RequiredArgsConstructor
public class BackupRunStatusPersister {

    private final DatabaseBackupRunRepository backupRunRepository;
    private final DatabaseRecoveryRunRepository recoveryRunRepository;

    @Transactional
    public DatabaseBackupRun saveBackupRun(DatabaseBackupRun run) {
        return backupRunRepository.saveAndFlush(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DatabaseBackupRun markBackupFailedRequiresNew(DatabaseBackupRun run) {
        return backupRunRepository.saveAndFlush(run);
    }

    @Transactional
    public DatabaseBackupRun markBackupFailedInCurrentTx(DatabaseBackupRun run) {
        return backupRunRepository.saveAndFlush(run);
    }

    @Transactional
    public DatabaseRecoveryRun saveRecoveryRun(DatabaseRecoveryRun run) {
        return recoveryRunRepository.saveAndFlush(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DatabaseRecoveryRun markRecoveryFailedRequiresNew(DatabaseRecoveryRun run) {
        return recoveryRunRepository.saveAndFlush(run);
    }

    @Transactional
    public DatabaseRecoveryRun markRecoveryFailedInCurrentTx(DatabaseRecoveryRun run) {
        return recoveryRunRepository.saveAndFlush(run);
    }
}
