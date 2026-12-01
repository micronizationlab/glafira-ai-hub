package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

/** Runtime boundary used by backup maintenance. The production implementation pauses pending delivery and the Core runtime. Only tests that explicitly inject fixture-local hooks bypass those production side effects; tests using the public two-argument constructor still exercise the real pause behavior. */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun beforeCommittedJournalCleanup()
    fun beforeCommittedMarkerPublication(journal: File) = Unit
    fun beforeDirectorySync(directory: File) = Unit
    fun afterDirectorySync(directory: File) = Unit
}

private object ProductionGlafiraBackupRuntimeHooks : GlafiraBackupRuntimeHooks {
    override suspend fun <T> withPaused(block: () -> T): T = PendingDeliveryRuntime.withPaused(block)
    override fun pauseForRestore(context: Context) = GlafiraCoreRuntimeOwner.pauseForRestore(context)
    override fun beforeCommittedJournalCleanup() = Unit
}

/** Portable logical Core data inside an authenticated archive; raw SQLite is local rollback only. */
class GlafiraCoreBackupCoordinator internal constructor(
    context: Context,
    private val taskStore: GlafiraTaskStore,
    private val rollbackCipher: GlafiraRollbackSnapshotCipher = GlafiraRollbackSnapshotCipher(),
    private val runtimeHooks: GlafiraBackupRuntimeHooks = ProductionGlafiraBackupRuntimeHooks
) {
    /** Preserve the original public construction API for callers outside this module. */
    constructor(context: Context, taskStore: GlafiraTaskStore) : this(
        context, taskStore, GlafiraRollbackSnapshotCipher(), ProductionGlafiraBackupRuntimeHooks
    )

    private val app = context.applicationContext
    private val portable = GlafiraPortableCoreSnapshot(taskStore)
    private val journal get() = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
    private val marker get() = File(journal, JOURNAL_MARKER)
    private val committedMarker get() = File(journal, COMMITTED_MARKER)
    private val safetyDatabase get() = File(journal, "database.db")
    private val safetyArchive get() = File(journal, "files.glb")

    suspend fun create(passphrase: CharArray): File = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                check(!hasInterruptedRestore(app)) { "Сначала завершите восстановление с прежним паролем." }
                createArchive(passphrase)
            } }
        }
    }

    suspend fun verify(archive: File, passphrase: CharArray): BackupVerification =
        GlafiraCoreMaintenanceGate.withExclusive {
            BackupArchive.withVerifiedEntry(app, archive, passphrase, GlafiraPortableCoreSnapshot.PATH) { entry, verification ->
                portable.readVerified(entry)
                verification
            }
        }

    suspend fun recover(passphrase: CharArray) = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                recoverInterruptedRestore(passphrase)
            } }
        }
    }

    suspend fun restore(archive: File, passphrase: CharArray): BackupVerification = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                recoverInterruptedRestore(passphrase)
                // Commit state is local to this restore attempt; a prior cleanup failure must
                // never make a later rollback look like a successful restore.
                var committedThisAttempt = false
                var primaryRestoreFailure: Exception? = null
                val selected = File(app.cacheDir, "glafira-selected-${UUID.randomUUID()}.glb")
                try {
                    require(archive.isFile && archive.length() in 1..MAX_ARCHIVE_BYTES)
                    archive.inputStream().use { input -> selected.outputStream().use { output ->
                        BackupArchive.copyBounded(input, output)
                    } }
                    val snapshot = BackupArchive.withVerifiedEntry(app, selected, passphrase, GlafiraPortableCoreSnapshot.PATH) { entry, _ ->
                        portable.readVerified(entry).also(portable::checkRestoreSupported)
                    }
                    prepareRollback(passphrase)
                    var completedVerification: BackupVerification? = null
                    var recoveryCleanedSnapshot = false
                    var snapshotCleanupAttempted = false
                    try {
                        val verification = BackupArchive.restore(app, selected, passphrase)
                        completedVerification = verification
                        syncRestoredFiles()
                        portable.restore(snapshot)
                        recoverPendingAfterRestore(app)
                        runtimeHooks.pauseForRestore(app)
                        checkpointDatabase()
                        snapshotCleanupAttempted = true
                        clearJournal { committedThisAttempt = true }
                        verification
                    } catch (error: Exception) {
                        // If marker publication reached rename but its first directory fsync failed,
                        // recovery below re-syncs this journal before treating it as committed.
                        val commitMarkerNeedsReconfirmation = committedMarker.isFile
                        val cleanupSucceeded = try {
                            recoveryCleanedSnapshot = recoverInterruptedRestore(passphrase) { committedThisAttempt = true }
                            if (recoveryCleanedSnapshot) snapshotCleanupAttempted = true
                            !marker.exists() && !committedMarker.exists()
                        } catch (rollback: Exception) {
                            error.addSuppressed(rollback)
                            false
                        }
                        if (!recoveryCleanedSnapshot) {
                            try {
                                snapshotCleanupAttempted = true
                                deleteCommittedPortableSnapshot()
                            } catch (cleanup: Exception) {
                                error.addSuppressed(cleanup)
                            }
                        }
                        // A marker seen here belongs to this attempt: any previous journal was
                        // recovered before the selected archive was read. Successful re-sync and
                        // cleanup therefore confirm this attempt's durable commit.
                        // Once this attempt's commit marker was fsynced, cleanup failure is
                        // not a restore failure: the selected data is committed. Leave the durable
                        // journal for the next recovery pass and report the verified restore result.
                        // A marker whose first directory fsync failed is different: it must be
                        // re-confirmed by recovery before success can be reported.
                        if (committedThisAttempt || (commitMarkerNeedsReconfirmation && cleanupSucceeded)) {
                            val verified = completedVerification ?: throw error
                            val journalPath = journal.toPath()
                            val recoveryEvidenceRemains = runCatching {
                                listOf(journalPath, marker.toPath(), committedMarker.toPath()).any { evidencePath ->
                                    val exists = Files.exists(evidencePath, LinkOption.NOFOLLOW_LINKS)
                                    val absent = Files.notExists(evidencePath, LinkOption.NOFOLLOW_LINKS)
                                    // An indeterminate filesystem result is recovery evidence:
                                    // never tell the owner that cleanup is complete when state is unknown.
                                    exists || !absent
                                }
                            }.getOrDefault(true)
                            if (recoveryEvidenceRemains) verified.copy(recoveryRequired = true) else verified
                        } else throw error
                    }
                } catch (error: Exception) {
                    primaryRestoreFailure = error
                    throw error
                } finally {
                    var cleanupFailure: Exception? = null
                    try {
                        if (Files.exists(selected.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                            check(selected.delete()) { "Не удалось удалить временную копию выбранного архива." }
                        }
                    } catch (failure: Exception) {
                        cleanupFailure = failure
                    }
                    try {
                        // Only use the finalizer as a fallback. clearJournal/recover may already
                        // have attempted snapshot cleanup; repeating its fsync can turn a durable
                        // committed restore into a spurious error or mask recoveryRequired.
                        if (!snapshotCleanupAttempted) {
                            snapshotCleanupAttempted = true
                            deleteCommittedPortableSnapshot()
                        }
                    } catch (failure: Exception) {
                        if (cleanupFailure == null) cleanupFailure = failure
                        else cleanupFailure?.addSuppressed(failure)
                    }
                    cleanupFailure?.let { cleanup ->
                        val primary = primaryRestoreFailure
                        if (primary != null) {
                            if (primary !== cleanup) primary.addSuppressed(cleanup)
                        } else if (committedThisAttempt) {
                            val recoveryPending = GlafiraBackupRecoveryStatus.hasInterruptedRestore(app)
                            val archivePath = selected.absolutePath
                            if (recoveryPending) {
                                throw IOException(
                                    "Восстановление зафиксировано, но очистка снимка/журнала не завершена; требуется recovery. Остаток выбранного архива: $archivePath",
                                    cleanup
                                )
                            }
                            throw IOException(
                                "Восстановление зафиксировано, но временный выбранный архив не удалён: $archivePath",
                                cleanup
                            )
                        } else throw cleanup
                    }
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val directory = File(app.filesDir, ".glafira-core-snapshot")
        // Never recursively erase an unexpected sibling left in the private staging
        // directory; remove only the known plaintext export and fail closed otherwise.
        deleteCommittedPortableSnapshot()
        check(directory.mkdirs())
        return try {
            portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
            BackupArchive.create(app, passphrase)
        } finally {
            deleteCommittedPortableSnapshot()
        }
    }

    internal fun prepareRollback(passphrase: CharArray) {
        check(!marker.exists())
        if (journal.exists()) check(journal.deleteRecursively())
        check(journal.mkdirs())
        try {
            synchronized(taskStore) {
                val consistentDatabase = taskStore.prepareConsistentSnapshotSource()
                sync(consistentDatabase)
                rollbackCipher.encrypt(consistentDatabase, safetyDatabase)
            }
            sync(safetyDatabase)
            val archive = BackupArchive.create(app, passphrase)
            try { archive.copyTo(safetyArchive, overwrite = false); sync(safetyArchive) }
            finally { archive.delete() }
            val pendingMarker = File(journal, "$JOURNAL_MARKER.tmp")
            FileOutputStream(pendingMarker).use {
                it.write("GLAFIRA_RESTORE_ROLLBACK_V3".toByteArray(Charsets.UTF_8)); it.fd.sync()
            }
            check(pendingMarker.renameTo(marker))
            syncDirectory(journal)
            syncDirectory(app.noBackupFilesDir)
        } catch (error: Exception) {
            if (!marker.exists()) journal.deleteRecursively()
            throw error
        }
    }

    private fun cleanupStaleDecryptedRollbackSnapshots() {
        val stale = app.cacheDir.listFiles { file ->
            file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
        }.orEmpty()
        stale.forEach { file ->
            check(!file.exists() || file.delete()) {
                "Не удалось удалить временный расшифрованный снимок; Core остаётся заблокирован."
            }
        }
    }

    /** Returns true when journal recovery already performed portable-snapshot cleanup. */
    private fun recoverInterruptedRestore(passphrase: CharArray, onCommitted: () -> Unit = {}): Boolean {
        check(!Files.isSymbolicLink(journal.toPath())) {
            "Обнаружена символическая ссылка вместо журнала восстановления; чтение и очистка остановлены."
        }
        val committedMarkerExists = Files.exists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)
        if (committedMarkerExists) {
            require(
                Files.isRegularFile(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(committedMarker.toPath()) &&
                    committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE
            ) {
                "Некорректная отметка завершения восстановления; журнал сохранён."
            }
            // Validate marker identity before touching any unrelated recovery temp.
            cleanupStaleDecryptedRollbackSnapshots()
            // Confirm the exact marker is durable before notifying the active restore
            // attempt; cleanup may still fail after the selected data is committed.
            syncDirectory(journal)
            onCommitted()
            cleanupCommittedJournal()
            return true
        }
        val pendingMarkerExists = Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)
        if (!pendingMarkerExists) {
            val journalExists = Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
            if (journalExists) {
                require(
                    Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isSymbolicLink(journal.toPath())
                ) {
                    "Некорректный каталог журнала восстановления; он сохранён."
                }
                val aliasPublicationTemp = File(journal, "rollback-key-alias.tmp").toPath()
                if (Files.exists(aliasPublicationTemp, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(aliasPublicationTemp, LinkOption.NOFOLLOW_LINKS)
                ) {
                    throw IOException("Публикация идентификатора ключа отката прервана; журнал сохранён для восстановления.")
                }
                val isEmpty = Files.newDirectoryStream(journal.toPath()).use { entries ->
                    !entries.iterator().hasNext()
                }
                if (!isEmpty) {
                    throw IOException("В журнале восстановления остались неизвестные данные без маркеров; они сохранены.")
                }
                Files.delete(journal.toPath())
                syncDirectory(app.noBackupFilesDir)
            }
            // An empty/absent journal is confirmed before orphan-temp cleanup.
            cleanupStaleDecryptedRollbackSnapshots()
            return false
        }
        require(
            Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(marker.toPath())
        ) {
            "Маркер восстановления заменён ссылкой или небезопасным файлом; Core заблокирован."
        }
        require(
            Files.isRegularFile(safetyArchive.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(safetyArchive.toPath()) &&
                Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(safetyDatabase.toPath())
        ) { "Повреждён или небезопасен журнал восстановления; Core заблокирован." }
        val markerVersion = marker.readText(Charsets.UTF_8).trim()
        val encryptedRollback = markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3"
        require(encryptedRollback || markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V2") {
            "Неподдерживаемая версия журнала восстановления; Core заблокирован."
        }
        // Only a fully validated journal may authorize cleanup of stale decrypted snapshots.
        cleanupStaleDecryptedRollbackSnapshots()
        val decryptedDatabase = if (encryptedRollback) {
            File(app.cacheDir, "glafira-rollback-recovery-${UUID.randomUUID()}.tmp")
        } else null
        val rollbackDatabase = decryptedDatabase ?: safetyDatabase
        try {
            // Decrypt and validate the database before applying the safety archive to live files.
            // A missing Keystore key must fail closed without regenerating a key or partially restoring files.
            if (encryptedRollback) rollbackCipher.decrypt(safetyDatabase, rollbackDatabase)
            taskStore.verifyConsistentSnapshot(rollbackDatabase)
            BackupArchive.verify(app, safetyArchive, passphrase)
            BackupArchive.restore(app, safetyArchive, passphrase)
            // The rollback archive's files must be durable before SQLite is checkpointed
            // and the committed marker makes this recovery irreversible.
            syncRestoredFiles()
            taskStore.restoreConsistentSnapshot(rollbackDatabase)
            runtimeHooks.pauseForRestore(app)
            checkpointDatabase()
            clearJournal()
            return true
        } catch (error: Exception) {
            throw IllegalStateException("Не удалось проверить или восстановить safety snapshot. Core остаётся заблокирован до успешного отката.", error)
        } finally {
            decryptedDatabase?.delete()
        }
    }

    /**
     * Commit is made durable before destructive cleanup starts. If cleanup is interrupted,
     * recover() sees COMMITTED_MARKER and resumes cleanup instead of attempting an obsolete rollback.
     * The pending marker and rollback artifacts remain intact until the commit marker is durable.
     */
    private fun clearJournal(onCommitted: () -> Unit = {}) {
        publishCommittedMarker(onCommitted)
        cleanupCommittedJournal()
    }

    private fun publishCommittedMarker(onCommitted: () -> Unit = {}) {
        runtimeHooks.beforeCommittedMarkerPublication(journal)
        val markerPath = committedMarker.toPath()
        val markerExists = Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS)
        val markerAbsent = Files.notExists(markerPath, LinkOption.NOFOLLOW_LINKS)
        check(markerExists || markerAbsent) {
            "Не удалось достоверно определить состояние маркера завершения; журнал сохранён."
        }
        if (markerExists) {
            require(
                Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(markerPath) &&
                    committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE
            ) { "Некорректный маркер завершения восстановления; журнал сохранён." }
            syncDirectory(journal)
            onCommitted()
            return
        }
        val temporary = File(journal, "$COMMITTED_MARKER.tmp")
        check(Files.notExists(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "Временный маркер завершения уже существует или небезопасен; журнал сохранён."
        }
        check(temporary.createNewFile()) { "Не удалось эксклюзивно создать временный маркер завершения." }
        FileOutputStream(temporary, false).use {
            it.write(COMMITTED_VALUE.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        check(temporary.renameTo(committedMarker)) {
            "Не удалось зафиксировать завершение восстановления; журнал сохранён."
        }
        require(
            Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(markerPath) &&
                committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE
        ) { "Опубликованный маркер завершения не прошёл проверку; журнал сохранён." }
        syncDirectory(journal)
        onCommitted()
    }

    /** Idempotent after the durable commit marker; never discards that marker on partial cleanup. */
    private fun cleanupCommittedJournal() {
        require(
            Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(journal.toPath()) &&
                Files.isRegularFile(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(committedMarker.toPath()) &&
                committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE
        ) {
            "Некорректная отметка или каталог завершения восстановления; журнал сохранён."
        }
        // Validate the complete cleanup set before deleting any rollback evidence.
        // Unknown files and symlinks are owner data, not disposable journal contents.
        val allowedEntries = setOf(
            COMMITTED_MARKER,
            JOURNAL_MARKER,
            "database.db",
            "files.glb",
            "$COMMITTED_MARKER.tmp",
            "$JOURNAL_MARKER.tmp"
        )
        val entries = Files.newDirectoryStream(journal.toPath()).use { stream -> stream.toList() }
        require(entries.all { entry ->
            entry.fileName.toString() in allowedEntries &&
                Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(entry)
        }) {
            "В журнале завершения восстановления обнаружены неизвестные или небезопасные данные; они сохранены."
        }
        runtimeHooks.beforeCommittedJournalCleanup()
        // Portable Core exports contain decrypted task/result data. Remove a crash-left
        // export before deleting the rollback evidence that makes recovery safe.
        deleteCommittedPortableSnapshot()
        check(!safetyArchive.exists() || safetyArchive.delete()) {
            "Не удалось удалить архив отката; журнал завершения сохранён."
        }
        check(!safetyDatabase.exists() || safetyDatabase.delete()) {
            "Не удалось удалить снимок отката; журнал завершения сохранён."
        }
        syncDirectory(journal)
        // The rollback key is no longer needed because the restored DB was checkpointed before
        // the durable commit marker was published. A key-delete failure leaves COMMITTED_MARKER.
        rollbackCipher.deleteKey()
        check(!marker.exists() || marker.delete()) {
            "Не удалось удалить маркер восстановления; маркер завершения сохранён."
        }
        syncDirectory(journal)
        check(committedMarker.delete()) { "Не удалось удалить маркер завершения восстановления." }
        syncDirectory(journal)
        // All rollback evidence and both markers are now durably gone; only empty-directory
        // removal and its parent fsync remain. The restore caller already recorded its commit.
        check(journal.deleteRecursively()) { "Не удалось удалить каталог журнала восстановления." }
        syncDirectory(app.noBackupFilesDir)
    }

    /** Remove only the known plaintext portable export; preserve unexpected staging data. */
    private fun deleteCommittedPortableSnapshot() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        val exists = Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
        val absent = Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)
        if (!exists && !absent) throw IOException("Не удалось определить состояние незашифрованного снимка Core.")
        if (exists) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) {
                throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
            }
            val exportExists = Files.exists(export, LinkOption.NOFOLLOW_LINKS)
            val exportAbsent = Files.notExists(export, LinkOption.NOFOLLOW_LINKS)
            if (!exportExists && !exportAbsent) throw IOException("Не удалось определить состояние файла снимка Core.")
            if (exportExists && (!Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(export))) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            // Remove the recognized plaintext export even when unknown siblings exist;
            // preserve those siblings and the containing directory for owner inspection.
            if (exportExists) Files.delete(export)
            syncDirectory(directory.toFile())
            val hasUnexpectedEntries = Files.newDirectoryStream(directory).use { entries ->
                entries.iterator().hasNext()
            }
            if (hasUnexpectedEntries) {
                throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные; они сохранены.")
            }
            Files.delete(directory)
        }
        syncDirectory(app.filesDir)
    }

    /** Make restored payload and directory entries durable before publishing COMMITTED_MARKER. */
    private fun syncRestoredFiles() {
        // Safe preferences are restored under dataDir/shared_prefs, not filesDir.
        // Their contents and directory entries must be durable before COMMITTED is published.
        val roots = listOf(
            app.filesDir,
            File(app.applicationInfo.dataDir, "shared_prefs")
        ).filter { it.exists() && it.isDirectory }
        roots.forEach { root ->
            root.walkTopDown().filter { it.isFile }.toList().forEach(::sync)
            root.walkTopDown().filter { it.isDirectory }.toList().asReversed().forEach(::syncDirectory)
        }
    }

    private fun checkpointDatabase() {
        taskStore.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use {
            require(it.moveToFirst() && it.getInt(0) == 0) { "Не удалось зафиксировать базу Core." }
        }
        val database = app.getDatabasePath("glafira_core_tasks.db")
        sync(database)
        syncDirectory(database.parentFile!!)
    }

    private fun sync(file: File) { FileOutputStream(file, true).use { it.fd.sync() } }
    private fun syncDirectory(directory: File) {
        runtimeHooks.beforeDirectorySync(directory)
        val fd = android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        runtimeHooks.afterDirectorySync(directory)
    }

    companion object {
        private const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
        private const val JOURNAL_DIRECTORY = "glafira-restore-journal"
        private const val JOURNAL_MARKER = "restore.pending"
        private const val COMMITTED_MARKER = "restore.committed"
        private const val COMMITTED_VALUE = "GLAFIRA_RESTORE_COMMITTED_V1"
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        fun hasInterruptedRestore(context: Context): Boolean {
            val app = context.applicationContext
            val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
            // Any surviving journal directory is recovery evidence, including an empty
            // directory left after marker deletion but before parent fsync/rmdir.
            val journalExists = Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
            val journalAbsent = Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
            // A surviving or indeterminate journal path always requires owner recovery.
            if (journalExists || !journalAbsent) return true
            val stale = app.cacheDir.listFiles { file ->
                file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
            }.orEmpty()
            return stale.any { it.exists() && !it.delete() }
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
