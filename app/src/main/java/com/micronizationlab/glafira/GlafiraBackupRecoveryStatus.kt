package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

private fun recoveryPathExistsNoFollow(path: Path): Boolean =
    try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        true
    } catch (_: NoSuchFileException) {
        false
    }

/**
 * Shared, storage-only recovery status boundary. Neither backup coordination nor pending
 * delivery owns this gate, preventing a dependency cycle between those runtime subsystems.
 */
internal object GlafiraBackupRecoveryStatus {
    private const val JOURNAL_DIRECTORY = "glafira-restore-journal"
    private const val JOURNAL_MARKER = "restore.pending"
    private const val COMMITTED_MARKER = "restore.committed"
    private const val PORTABLE_SNAPSHOT_DIRECTORY = ".glafira-core-snapshot"
    private const val PARENT_SYNC_PENDING_FILE = ".glafira-restore-parent-sync.pending"
    private const val SNAPSHOT_PARENT_SYNC_PENDING_FILE = ".glafira-snapshot-parent-sync.pending"
    private val pendingParentDirectorySyncPaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingSnapshotParentDirectorySyncPaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val activePortableSnapshotFileKeys = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val activePortableSnapshotCleanupKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val snapshotOwnershipLock = Any()

    private fun parentDirectoryKey(context: Context): String =
        context.applicationContext.noBackupFilesDir.toPath().toAbsolutePath().normalize().toString()

    private fun pendingParentSyncFile(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, PARENT_SYNC_PENDING_FILE)

    internal fun markParentDirectorySyncPending(context: Context) {
        val app = context.applicationContext
        val marker = pendingParentSyncFile(app)
        val path = marker.toPath()
        if (recoveryPathExistsNoFollow(path)) {
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Маркер незавершённой синхронизации заменён небезопасным объектом.")
            }
        } else {
            java.io.FileOutputStream(marker).use { stream ->
                stream.write("GLAFIRA_PARENT_SYNC_PENDING_V1".toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
        }
        val parentFd = android.system.Os.open(app.noBackupFilesDir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(parentFd) } finally { android.system.Os.close(parentFd) }
        pendingParentDirectorySyncPaths.add(parentDirectoryKey(app))
    }

    internal fun isParentDirectorySyncPending(context: Context): Boolean {
        val app = context.applicationContext
        val path = pendingParentSyncFile(app).toPath()
        return pendingParentDirectorySyncPaths.contains(parentDirectoryKey(app)) ||
            recoveryPathExistsNoFollow(path)
    }

    internal fun clearParentDirectorySyncPending(context: Context) {
        val app = context.applicationContext
        val marker = pendingParentSyncFile(app).toPath()
        if (recoveryPathExistsNoFollow(marker)) {
            if (Files.isSymbolicLink(marker) || !Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Маркер незавершённой синхронизации заменён небезопасным объектом.")
            }
            Files.delete(marker)
            val fd = android.system.Os.open(app.noBackupFilesDir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        }
        pendingParentDirectorySyncPaths.remove(parentDirectoryKey(app))
    }

    private fun snapshotParentDirectoryKey(context: Context): String =
        context.applicationContext.filesDir.toPath().toAbsolutePath().normalize().toString()

    private fun pendingSnapshotParentSyncFile(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, SNAPSHOT_PARENT_SYNC_PENDING_FILE)

    internal fun markSnapshotParentDirectorySyncPending(context: Context) {
        val app = context.applicationContext
        val marker = pendingSnapshotParentSyncFile(app)
        val path = marker.toPath()
        if (!recoveryPathExistsNoFollow(path)) {
            java.io.FileOutputStream(marker).use { stream ->
                stream.write("GLAFIRA_SNAPSHOT_PARENT_SYNC_PENDING_V1".toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
        } else if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Маркер синхронизации каталога снимка заменён небезопасным объектом.")
        }
        val fd = android.system.Os.open(app.noBackupFilesDir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        pendingSnapshotParentDirectorySyncPaths.add(snapshotParentDirectoryKey(app))
    }

    internal fun isSnapshotParentDirectorySyncPending(context: Context): Boolean {
        val app = context.applicationContext
        return pendingSnapshotParentDirectorySyncPaths.contains(snapshotParentDirectoryKey(app)) ||
            recoveryPathExistsNoFollow(pendingSnapshotParentSyncFile(app).toPath())
    }

    internal fun clearSnapshotParentDirectorySyncPending(context: Context) {
        val app = context.applicationContext
        val path = pendingSnapshotParentSyncFile(app).toPath()
        if (recoveryPathExistsNoFollow(path)) {
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Маркер синхронизации каталога снимка заменён небезопасным объектом.")
            }
            Files.delete(path)
            val fd = android.system.Os.open(app.noBackupFilesDir.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        }
        pendingSnapshotParentDirectorySyncPaths.remove(snapshotParentDirectoryKey(app))
    }

    internal fun beginPortableSnapshot(context: Context): String {
        val path = File(context.applicationContext.filesDir, PORTABLE_SNAPSHOT_DIRECTORY)
            .toPath().toAbsolutePath().normalize()
        val key = path.toString()
        synchronized(snapshotOwnershipLock) {
            check(!recoveryPathExistsNoFollow(path)) {
                "Существующий переносимый снимок не принадлежит текущему экспорту; требуется восстановление."
            }
            // createDirectory is exclusive: an entry created after the preflight cannot be
            // mistaken for the directory owned by this backup operation.
            Files.createDirectory(path)
            try {
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                check(attributes.isDirectory && !Files.isSymbolicLink(path)) {
                    "Каталог переносимого снимка был заменён небезопасным объектом."
                }
                val fileKey = attributes.fileKey()?.toString()
                    ?: throw IOException("Файловая система не предоставляет идентификатор каталога снимка.")
                check(activePortableSnapshotFileKeys.putIfAbsent(key, fileKey) == null) {
                    "Экспорт переносимого снимка Core уже выполняется."
                }
            } catch (error: Exception) {
                runCatching {
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) {
                        Files.delete(path)
                    }
                }.exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
        }
        return key
    }

    internal fun ownsPortableSnapshot(context: Context, snapshotKey: String): Boolean {
        val path = File(context.applicationContext.filesDir, PORTABLE_SNAPSHOT_DIRECTORY)
            .toPath().toAbsolutePath().normalize()
        if (path.toString() != snapshotKey) return false
        return synchronized(snapshotOwnershipLock) {
            val expectedFileKey = activePortableSnapshotFileKeys[snapshotKey] ?: return@synchronized false
            if (!recoveryPathExistsNoFollow(path) || Files.isSymbolicLink(path) ||
                !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
            ) return@synchronized false
            val actualFileKey = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .fileKey()?.toString()
            actualFileKey == expectedFileKey
        }
    }

    internal fun beginPortableSnapshotCleanup(context: Context, snapshotKey: String): Boolean {
        val path = File(context.applicationContext.filesDir, PORTABLE_SNAPSHOT_DIRECTORY)
            .toPath().toAbsolutePath().normalize()
        if (path.toString() != snapshotKey) return false
        return synchronized(snapshotOwnershipLock) {
            val expectedFileKey = activePortableSnapshotFileKeys[snapshotKey] ?: return@synchronized false
            if (!recoveryPathExistsNoFollow(path) || Files.isSymbolicLink(path) ||
                !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
            ) return@synchronized false
            val actualFileKey = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .fileKey()?.toString()
            if (actualFileKey != expectedFileKey) return@synchronized false
            activePortableSnapshotCleanupKeys.add(snapshotKey)
        }
    }

    internal fun endPortableSnapshot(snapshotKey: String) {
        synchronized(snapshotOwnershipLock) {
            activePortableSnapshotCleanupKeys.remove(snapshotKey)
            activePortableSnapshotFileKeys.remove(snapshotKey)
        }
    }

    /** Fast fail-closed gate for a caller already holding GlafiraFileMaintenance's exclusive lease. */
    fun hasInterruptedRestoreFast(context: Context): Boolean {
        return try {
            val app = context.applicationContext
            val journalPath = File(app.noBackupFilesDir, JOURNAL_DIRECTORY).toPath()
            if (recoveryPathExistsNoFollow(journalPath) ||
                BackupArchive.hasRestoreReplacementTemps(app) ||
                hasStaleRollbackVerificationTemps(app)
            ) {
                true
            } else if (isParentDirectorySyncPending(app) || isSnapshotParentDirectorySyncPending(app)) {
                true
            } else {
                val portableSnapshot = File(app.filesDir, PORTABLE_SNAPSHOT_DIRECTORY).toPath()
                val snapshotKey = portableSnapshot.toAbsolutePath().normalize().toString()
                synchronized(snapshotOwnershipLock) {
                    val activeFileKey = activePortableSnapshotFileKeys[snapshotKey]
                    if (activeFileKey == null) {
                        recoveryPathExistsNoFollow(portableSnapshot)
                    } else if (activePortableSnapshotCleanupKeys.contains(snapshotKey) &&
                        !recoveryPathExistsNoFollow(portableSnapshot)
                    ) {
                        // Re-read after observing deletion: the owner may have published the
                        // durable parent-sync marker after the optimistic check above.
                        isSnapshotParentDirectorySyncPending(app)
                    } else if (!recoveryPathExistsNoFollow(portableSnapshot) ||
                        Files.isSymbolicLink(portableSnapshot) ||
                        !Files.isDirectory(portableSnapshot, LinkOption.NOFOLLOW_LINKS)
                    ) {
                        true
                    } else {
                        val actualFileKey = Files.readAttributes(
                            portableSnapshot,
                            BasicFileAttributes::class.java,
                            LinkOption.NOFOLLOW_LINKS
                        ).fileKey()?.toString()
                        actualFileKey != activeFileKey
                    }
                }
            }
        } catch (_: Exception) {
            true
        }
    }

    fun hasInterruptedRestore(context: Context): Boolean {
        val app = context.applicationContext
        return runCatching {
            val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
            val journalPath = journal.toPath()
            if (recoveryPathExistsNoFollow(journalPath)) {
                // Check the durable journal boundary first. The writer publishes its parent
                // sync marker before rmdir; observing either boundary must keep dispatch blocked.
                if (Files.isSymbolicLink(journalPath) ||
                    !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)
                ) {
                    return@runCatching true
                }
                return@runCatching true
            }
            // Process-local sets accelerate same-process checks, but durable markers survive
            // process death and keep dispatch blocked after journal or snapshot rmdir.
            if (isParentDirectorySyncPending(app) || isSnapshotParentDirectorySyncPending(app) ||
                BackupArchive.hasRestoreReplacementTemps(app) ||
                hasStaleRollbackVerificationTemps(app)
            ) {
                return@runCatching true
            }
            val portableSnapshot = File(app.filesDir, PORTABLE_SNAPSHOT_DIRECTORY).toPath()
            val snapshotKey = portableSnapshot.toAbsolutePath().normalize().toString()
            // Serialize the ownership decision with begin/end so a finishing backup cannot
            // be observed as "directory exists + owner already released".
            val unownedSnapshotExists = synchronized(snapshotOwnershipLock) {
                val activeFileKey = activePortableSnapshotFileKeys[snapshotKey]
                if (activeFileKey == null) {
                    val snapshotExists = recoveryPathExistsNoFollow(portableSnapshot)
                    snapshotExists || isSnapshotParentDirectorySyncPending(app)
                } else if (activePortableSnapshotCleanupKeys.contains(snapshotKey) &&
                    !recoveryPathExistsNoFollow(portableSnapshot)
                ) {
                    // Re-read after observing deletion: the owner may have published the
                    // durable parent-sync marker after the optimistic check above.
                    isSnapshotParentDirectorySyncPending(app)
                } else if (!recoveryPathExistsNoFollow(portableSnapshot) ||
                    Files.isSymbolicLink(portableSnapshot) ||
                    !Files.isDirectory(portableSnapshot, LinkOption.NOFOLLOW_LINKS)
                ) {
                    true
                } else {
                    val actualFileKey = Files.readAttributes(
                        portableSnapshot,
                        BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS
                    ).fileKey()?.toString()
                    actualFileKey != activeFileKey
                }
            }
            if (unownedSnapshotExists) return@runCatching true
            val stale = app.cacheDir.listFiles { file ->
                file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
            } ?: throw IOException("Не удалось проверить каталог временных снимков восстановления.")
            stale.any { recoveryPathExistsNoFollow(it.toPath()) }
        }.getOrDefault(true)
    }
    private fun hasStaleRollbackVerificationTemps(app: Context): Boolean {
        val stale = app.cacheDir.listFiles { file ->
            (file.name.startsWith("glafira-rollback-recovery-") ||
                file.name.startsWith("glafira-committed-rollback-verify-") ||
                file.name.startsWith("glafira-uncommitted-rollback-verify-")) &&
                file.name.endsWith(".tmp")
        } ?: throw IOException("Не удалось проверить каталог временных снимков восстановления.")
        return stale.any { recoveryPathExistsNoFollow(it.toPath()) }
    }

}
