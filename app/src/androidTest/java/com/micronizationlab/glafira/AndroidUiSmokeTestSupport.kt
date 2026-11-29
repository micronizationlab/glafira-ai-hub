package com.micronizationlab.glafira

import android.content.Context
import java.io.File

/**
 * UI smoke tests must never repair or erase recovery state: rollback evidence belongs
 * to the recovery flow and must remain available for explicit recovery/owner inspection.
 *
 * These UI tests require a clean fixture. If recovery evidence exists, fail before
 * changing preferences or launching MainActivity (startup may otherwise consume it).
 */
internal fun resetRecoveryJournalForUiSmokeTest(context: Context) {
    val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
    check(!journal.exists()) {
        "Recovery journal exists; preserve it and run the dedicated recovery flow before UI smoke tests"
    }
    val staleRollback = context.cacheDir.listFiles { file ->
        file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
    }.orEmpty()
    check(staleRollback.isEmpty()) {
        "Decrypted rollback evidence exists; preserve it and run the dedicated recovery flow before UI smoke tests"
    }
}
