package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** Signals that restore committed but durable journal cleanup still needs recovery. */
class CommittedRestoreCleanupPendingException(
    val verification: BackupVerification,
    cause: Throwable
) : IOException(
    "Восстановление завершено, но очистка временных данных не завершена; Core остаётся заблокирован до recovery.",
    cause
) {
    var leftoverArchivePath: String? = null
}

class CommittedRestoreArchiveCleanupException(
    val verification: BackupVerification,
    val archivePath: String,
    cause: Throwable
) : IOException(
    "Восстановление завершено, но временная зашифрованная копия архива не удалена: $archivePath",
    cause
)

/** Runtime boundary used by backup maintenance. The production implementation pauses pending delivery and the Core runtime. Only tests that explicitly inject fixture-local hooks bypass those production side effects; tests using the public two-argument constructor still exercise the real pause behavior. */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun beforeCommittedJournalCleanup()
    fun beforeRollbackJournalReservation() = Unit
    fun beforeCommittedJournalDirectoryDelete() = Unit
    fun beforeDirectorySync(directory: File) = Unit
    fun afterDirectorySync(directory: File) = Unit
    fun beforePortableSnapshotParentDirectorySync(directory: File) = Unit
    fun afterPortableSnapshotParentDirectorySync(directory: File) = Unit
}

private fun pathExistsNoFollow(path: Path): Boolean =
    try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        true
    } catch (_: NoSuchFileException) {
        false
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
    private val rollbackKeyAliasMarker get() = File(journal, "rollback-key-alias")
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
            BackupArchive.withVerifiedPortableSnapshot(
                app,
                archive,
                passphrase,
                GlafiraPortableCoreSnapshot.PATH
            ) { entry, verification ->
                portable.readVerified(entry)
                verification
            }
        }

    suspend fun recover(passphrase: CharArray): Unit = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                recoverInterruptedRestore(passphrase)
                Unit
            } }
        }
    }

    /**
     * Preserve an unmarked, non-empty journal as owner-review evidence without interpreting
     * or deleting its contents. The active recovery path is released only after the parent
     * directory rename has been durably synchronized.
     */
    suspend fun preserveUnmarkedRollbackJournalForOwnerReview(): File = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                val journalPath = journal.toPath()
                check(Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS) &&
                    Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(journalPath)
                ) { "There is no safe markerless rollback journal to preserve." }
                check(Files.notExists(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    Files.notExists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)
                ) { "A marked rollback journal must be recovered, not quarantined." }
                val hasEntries = Files.newDirectoryStream(journalPath).use { entries -> entries.iterator().hasNext() }
                check(hasEntries) { "The rollback journal is empty; ordinary recovery can remove it safely." }
                val originalKey = Files.readAttributes(
                    journalPath,
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS
                ).fileKey() ?: throw IOException("Markerless rollback journal identity is unavailable.")
                val preserved = File(app.noBackupFilesDir, "$UNVERIFIED_JOURNAL_PREFIX${UUID.randomUUID()}")
                check(Files.notExists(preserved.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    "The owner-review journal destination already exists."
                }
                GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
                Files.move(journalPath, preserved.toPath())
                val preservedKey = Files.readAttributes(
                    preserved.toPath(),
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS
                ).fileKey()
                check(preservedKey == originalKey && Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                    "The markerless journal was not moved intact; preserve both paths for owner review."
                }
                syncParentAfterJournalRemoval()
                cleanupStaleDecryptedRollbackSnapshots()
                preserved
            } }
        }
    }

    suspend fun restore(archive: File, passphrase: CharArray): BackupVerification = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                var committedThisAttempt = false
                var completedVerificationForAttempt: BackupVerification? = null
                var primaryRestoreFailure: Exception? = null
                val selected = File(app.cacheDir, "glafira-selected-${UUID.randomUUID()}.glb")
                try {
                    // Preflight is inside the protected try/finally: even a failed recovery
                    // must still attempt plaintext-export and selected-archive cleanup.
                    // Preserve unknown markerless journal entries until the selected archive
                    // is authenticated; prepareRollback then rejects the nonempty journal.
                    recoverInterruptedRestore(passphrase, preflightOnly = true)
                    require(archive.isFile && archive.length() in 1..MAX_ARCHIVE_BYTES)
                    archive.inputStream().use { input -> selected.outputStream().use { output ->
                        BackupArchive.copyBounded(input, output)
                    } }
                    val snapshot = BackupArchive.withVerifiedPortableSnapshot(
                        app,
                        selected,
                        passphrase,
                        GlafiraPortableCoreSnapshot.PATH
                    ) { entry, _ ->
                        portable.readVerified(entry).also(portable::checkRestoreSupported)
                    }
                    // Reject unexpected staging data before creating rollback artifacts;
                    // a failed preflight must not leave a journal for work that never began.
                    validatePortableSnapshotDirectoryForRestore()
                    prepareRollback(passphrase)
                    var completedVerification: BackupVerification? = null
                    var recoveryCleanedSnapshot = false
                    try {
                        val verification = BackupArchive.restore(app, selected, passphrase)
                        completedVerification = verification
                        completedVerificationForAttempt = verification
                        syncRestoredFiles()
                        portable.restore(snapshot)
                        recoverPendingAfterRestore(app)
                        runtimeHooks.pauseForRestore(app)
                        checkpointDatabase()
                        // Recheck after archive installation and before publishing COMMITTED.
                        validatePortableSnapshotDirectoryForRestore()
                        clearJournal(
                            onCommitted = { committedThisAttempt = true },
                            onSnapshotCleaned = { recoveryCleanedSnapshot = true }
                        )
                        verification
                    } catch (error: Exception) {
                        val commitMarkerNeedsReconfirmation = try {
                            pathExistsNoFollow(committedMarker.toPath())
                        } catch (markerReadFailure: Exception) {
                            // Preserve the original restore error and still attempt recovery;
                            // an unreadable marker is not permission to skip reconciliation.
                            if (markerReadFailure !== error) error.addSuppressed(markerReadFailure)
                            false
                        }
                        val cleanupSucceeded = try {
                            recoverInterruptedRestore(
                                passphrase,
                                snapshotCleanupAlreadyDurable = recoveryCleanedSnapshot,
                                onSnapshotCleaned = { recoveryCleanedSnapshot = true },
                                onCommitted = { committedThisAttempt = true }
                            )
                            !pathExistsNoFollow(journal.toPath())
                        } catch (rollback: Exception) {
                            error.addSuppressed(rollback)
                            false
                        }
                        if (commitMarkerNeedsReconfirmation && cleanupSucceeded) {
                            // Recovery has validated and completed cleanup of this attempt's
                            // durable commit marker; preserve committed semantics in finally.
                            committedThisAttempt = true
                        }
                        if (!recoveryCleanedSnapshot) {
                            try {
                                deleteCommittedPortableSnapshot(
                                    onSnapshotCleaned = { recoveryCleanedSnapshot = true }
                                )
                            } catch (cleanup: Exception) {
                                error.addSuppressed(cleanup)
                            }
                        }
                        if (committedThisAttempt && !cleanupSucceeded) {
                            val verification = completedVerificationForAttempt ?: throw error
                            val pending = CommittedRestoreCleanupPendingException(verification, error)
                            throw pending
                        }
                        if (committedThisAttempt || (commitMarkerNeedsReconfirmation && cleanupSucceeded)) {
                            completedVerification ?: throw error
                        } else {
                            throw error
                        }
                    }
                } catch (error: Exception) {
                    primaryRestoreFailure = error
                    throw error
                } finally {
                    var cleanupFailure: Exception? = null
                    fun recordCleanupFailure(failure: Exception) {
                        val existing = cleanupFailure
                        if (existing == null) cleanupFailure = failure else existing.addSuppressed(failure)
                    }
                    try {
                        if (pathExistsNoFollow(selected.toPath())) {
                            check(selected.delete()) { "Не удалось удалить временную копию выбранного архива." }
                        }
                    } catch (cleanup: Exception) {
                        recordCleanupFailure(cleanup)
                    }
                    (primaryRestoreFailure as? CommittedRestoreCleanupPendingException)?.leftoverArchivePath =
                        if (runCatching { pathExistsNoFollow(selected.toPath()) }.getOrDefault(true)) {
                            selected.absolutePath
                        } else {
                            null
                        }
                    try {
                        cleanupPortableSnapshotPreservingUnexpected()
                    } catch (cleanup: Exception) {
                        recordCleanupFailure(cleanup)
                    }
                    cleanupFailure?.let { cleanup ->
                        val primary = primaryRestoreFailure
                        if (primary != null) {
                            // Preserve the restore/recovery failure as the visible exception.
                            // Cleanup diagnostics remain attached instead of masking the
                            // actionable message that tells the owner Core is still blocked.
                            if (primary !== cleanup) primary.addSuppressed(cleanup)
                        } else if (committedThisAttempt) {
                            val verification = completedVerificationForAttempt
                                ?: throw IOException("Восстановление зафиксировано, но результат проверки недоступен.", cleanup)
                            if (pathExistsNoFollow(selected.toPath())) {
                                throw CommittedRestoreArchiveCleanupException(
                                    verification,
                                    selected.absolutePath,
                                    cleanup
                                )
                            }
                            throw CommittedRestoreCleanupPendingException(verification, cleanup)
                        } else {
                            throw cleanup
                        }
                    }
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val snapshotKey = GlafiraBackupRecoveryStatus.beginPortableSnapshot(app)
        try {
            check(GlafiraBackupRecoveryStatus.ownsPortableSnapshot(app, snapshotKey)) {
                "Каталог переносимого снимка был заменён после эксклюзивного резервирования."
            }
            var createdArchive: File? = null
            var primaryFailure: Exception? = null
            try {
                portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
                val archive = BackupArchive.create(app, passphrase)
                createdArchive = archive
                return archive
            } catch (error: Exception) {
                primaryFailure = error
                throw error
            } finally {
                try {
                    cleanupPortableSnapshotPreservingUnexpected()
                } catch (cleanup: Exception) {
                    if (primaryFailure != null) {
                        primaryFailure.addSuppressed(cleanup)
                    } else {
                        val archive = createdArchive
                        if (archive != null) {
                            val archiveRemovalFailure = runCatching {
                                if (pathExistsNoFollow(archive.toPath())) {
                                    check(archive.delete()) {
                                        "Не удалось удалить временный архив ${archive.absolutePath}."
                                    }
                                }
                            }.exceptionOrNull()
                            if (archiveRemovalFailure != null) {
                                cleanup.addSuppressed(archiveRemovalFailure)
                                throw IOException(
                                    "Очистка снимка Core не удалась; временный зашифрованный архив остался по пути ${archive.absolutePath}.",
                                    cleanup
                                )
                            }
                        }
                        throw cleanup
                    }
                }
            }
        } finally {
            GlafiraBackupRecoveryStatus.endPortableSnapshot(snapshotKey)
        }
    }

    internal fun prepareRollback(passphrase: CharArray) {
        val journalPath = journal.toPath()
        if (pathExistsNoFollow(journalPath)) {
            if (Files.isSymbolicLink(journalPath) ||
                !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Журнал восстановления заменён ссылкой или файлом; существующие данные сохранены.")
            }
            val hasUnexpectedEntries = Files.newDirectoryStream(journalPath).use { entries ->
                entries.iterator().hasNext()
            }
            if (hasUnexpectedEntries) {
                throw IOException("Каталог журнала восстановления содержит данные; они сохранены для проверки.")
            }
            Files.delete(journalPath)
        }
        runtimeHooks.beforeRollbackJournalReservation()
        Files.createDirectory(journalPath)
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
            if (!pathExistsNoFollow(marker.toPath())) {
                try {
                    cleanupFailedRollbackPreparation()
                } catch (cleanup: Exception) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        }
    }

    private fun rollbackCipherForJournal(): GlafiraRollbackSnapshotCipher {
        if (!pathExistsNoFollow(rollbackKeyAliasMarker.toPath())) return rollbackCipher
        requireSafeJournalEntry(rollbackKeyAliasMarker)
        val alias = rollbackKeyAliasMarker.readText(Charsets.UTF_8).trim()
        if (alias.isBlank() || alias.length > 180 ||
            !alias.matches(Regex("[A-Za-z0-9_.-]{1,180}"))
        ) {
            throw IOException("Идентификатор ключа отката повреждён; журнал сохранён.")
        }
        return GlafiraRollbackSnapshotCipher(alias)
    }

    private fun syncParentAfterJournalRemoval() {
        try {
            syncDirectory(app.noBackupFilesDir)
            GlafiraBackupRecoveryStatus.clearParentDirectorySyncPending(app)
        } catch (error: Exception) {
            try {
                GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
            } catch (pendingMarkerFailure: Exception) {
                if (pendingMarkerFailure !== error) error.addSuppressed(pendingMarkerFailure)
            }
            throw error
        }
    }

    /** Remove only artifacts this preparation owns; unknown entries remain for inspection. */
    private fun cleanupFailedRollbackPreparation() {
        val ownedArtifacts = listOf(
            safetyDatabase.toPath(),
            safetyArchive.toPath(),
            File(journal, "$JOURNAL_MARKER.tmp").toPath()
        )
        ownedArtifacts.forEach { path ->
            if (!pathExistsNoFollow(path)) return@forEach
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Невозможно безопасно удалить артефакт подготовки отката; данные сохранены.")
            }
            Files.delete(path)
        }
        val journalPath = journal.toPath()
        if (pathExistsNoFollow(journalPath)) {
            if (Files.isSymbolicLink(journalPath) || !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Каталог журнала заменён ссылкой или файлом; данные сохранены.")
            }
            val hasUnexpectedEntries = Files.newDirectoryStream(journalPath).use { entries ->
                entries.iterator().hasNext()
            }
            if (hasUnexpectedEntries) {
                throw IOException("Неизвестные данные журнала сохранены для проверки.")
            }
            GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
            Files.delete(journalPath)
            syncParentAfterJournalRemoval()
        }
    }

    private fun cleanupStaleDecryptedRollbackSnapshots() {
        val stale = app.cacheDir.listFiles { file ->
            (file.name.startsWith("glafira-rollback-recovery-") ||
                file.name.startsWith("glafira-committed-rollback-verify-") ||
                file.name.startsWith("glafira-uncommitted-rollback-verify-")) &&
                file.name.endsWith(".tmp")
        } ?: throw IOException("Не удалось прочитать каталог временных снимков восстановления.")
        stale.forEach { file ->
            val path = file.toPath()
            if (pathExistsNoFollow(path)) {
                try {
                    Files.delete(path)
                } catch (error: IOException) {
                    throw IOException(
                        "Не удалось удалить временный расшифрованный снимок; Core остаётся заблокирован.",
                        error
                    )
                }
            }
        }
    }

    /**
     * Preserve unknown markerless journal entries during archive preflight. The selected
     * archive is authenticated first; prepareRollback then rejects the nonempty journal.
     * Explicit recover() remains strict and reports unknown entries immediately.
     */
    private fun hasUnknownMarkerlessJournalEntries(): Boolean {
        return try {
            val journalPath = journal.toPath()
            if (!pathExistsNoFollow(journalPath)) {
                false
            } else if (pathExistsNoFollow(marker.toPath()) || pathExistsNoFollow(committedMarker.toPath())) {
                false
            } else {
                requireSafeJournalDirectory()
                requireSafeJournalEntries()
                val knownPreparationArtifacts = setOf(
                    "database.db", "files.glb", "$JOURNAL_MARKER.tmp",
                    "rollback-key-alias", "rollback-key-alias.tmp"
                )
                Files.newDirectoryStream(journalPath).use { entries ->
                    entries.any { entry ->
                        entry.fileName.toString() !in knownPreparationArtifacts ||
                            Files.isSymbolicLink(entry) ||
                            !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                    }
                }
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun requireSafeJournalDirectory() {
        val path = journal.toPath()
        if (pathExistsNoFollow(path) &&
            (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
        ) throw IOException("Каталог журнала восстановления заменён ссылкой или файлом.")
    }

    private fun requireSafeJournalEntries() {
        requireSafeJournalDirectory()
        if (!pathExistsNoFollow(journal.toPath())) return
        Files.newDirectoryStream(journal.toPath()).use { entries ->
            entries.forEach { entry ->
                if (Files.isSymbolicLink(entry) || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Журнал восстановления содержит небезопасный элемент: ${entry.fileName}")
                }
            }
        }
    }

    private fun requireSafeJournalEntry(file: File) {
        val path = file.toPath()
        if (pathExistsNoFollow(path) &&
            (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        ) throw IOException("Небезопасный элемент журнала восстановления: ${file.name}")
    }

    /** Returns true when journal recovery already performed portable-snapshot cleanup. */
    private fun recoverInterruptedRestore(
        passphrase: CharArray,
        snapshotCleanupAlreadyDurable: Boolean = false,
        onSnapshotCleaned: () -> Unit = {},
        onCommitted: () -> Unit = {},
        preflightOnly: Boolean = false
    ): Boolean {
        var snapshotCleanupWasAlreadyDurable = snapshotCleanupAlreadyDurable
        // Retry both parent durability barriers before any recovery gate can be released.
        if (GlafiraBackupRecoveryStatus.isParentDirectorySyncPending(app)) {
            syncDirectory(app.noBackupFilesDir)
            GlafiraBackupRecoveryStatus.clearParentDirectorySyncPending(app)
        }
        if (GlafiraBackupRecoveryStatus.isSnapshotParentDirectorySyncPending(app)) {
            syncPortableSnapshotParentDirectory()
            GlafiraBackupRecoveryStatus.clearSnapshotParentDirectorySyncPending(app)
            snapshotCleanupWasAlreadyDurable = true
        }
        val journalPath = journal.toPath()
        if (pathExistsNoFollow(journalPath)) {
            if (Files.isSymbolicLink(journalPath)) {
                throw IOException("Путь журнала восстановления заменён символической ссылкой; чтение и очистка остановлены.")
            }
            if (!Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Путь журнала восстановления занят обычным файлом; чтение и очистка остановлены.")
            }
        }
        BackupArchive.cleanupRestoreReplacementTemps(app)
        if (preflightOnly && hasUnknownMarkerlessJournalEntries()) return false
        if ((pathExistsNoFollow(marker.toPath()) && Files.isSymbolicLink(marker.toPath())) ||
            (pathExistsNoFollow(committedMarker.toPath()) && Files.isSymbolicLink(committedMarker.toPath()))
        ) {
            throw IOException("Обнаружена символическая ссылка вместо маркера восстановления; откатные данные сохранены.")
        }
        cleanupStaleDecryptedRollbackSnapshots()
        if (pathExistsNoFollow(committedMarker.toPath())) {
            // Re-sync and validate this exact commit marker before cleanup can fail.
            // Callers must preserve committed semantics even if only cleanup remains.
            require(committedMarker.isFile && committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE) {
                "Некорректная отметка завершения восстановления; журнал сохранён."
            }
            syncDirectory(journal)
            onCommitted()
            cleanupCommittedJournal(onSnapshotCleaned, snapshotCleanupWasAlreadyDurable)
            return true
        }
        if (!pathExistsNoFollow(marker.toPath())) {
            // Remove only the recognized plaintext export before inspecting the journal.
            // This cleanup never deletes unknown journal siblings.
            val snapshotDirectory = File(app.filesDir, ".glafira-core-snapshot")
            val snapshotExisted = pathExistsNoFollow(snapshotDirectory.toPath())
            cleanupPortableSnapshotPreservingUnexpected()
            val snapshotCleaned = snapshotExisted && !pathExistsNoFollow(snapshotDirectory.toPath())

            if (pathExistsNoFollow(journalPath)) {
                val entries = Files.newDirectoryStream(journalPath).use { stream -> stream.toList() }
                val knownPreparationArtifacts = setOf("database.db", "files.glb", rollbackKeyAliasMarker.name, "$JOURNAL_MARKER.tmp")
                val onlyKnownRegularFiles = entries.all { entry ->
                    entry.fileName.toString() in knownPreparationArtifacts &&
                        !Files.isSymbolicLink(entry) &&
                        Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                }
                if (entries.isNotEmpty() && onlyKnownRegularFiles) {
                    // A legacy alias marker can authorize key deletion only after the encrypted
                    // database decrypts and passes the Core consistency validator.
                    if (pathExistsNoFollow(rollbackKeyAliasMarker.toPath())) {
                        if (pathExistsNoFollow(File(journal, "rollback-key-alias.tmp").toPath())) {
                            throw IOException("Временный идентификатор ключа отката не опубликован; журнал сохранён.")
                        }
                        val journalCipher = rollbackCipherForJournal()
                        if (journalCipher.keyExists()) {
                            if (!Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                                throw IOException("Снимок отката отсутствует; ключ и журнал сохранены.")
                            }
                            val verify = File(app.cacheDir, "glafira-uncommitted-rollback-verify-${UUID.randomUUID()}.tmp")
                            var verificationFailure: Throwable? = null
                            try {
                                journalCipher.decrypt(safetyDatabase, verify)
                                taskStore.verifyConsistentSnapshot(verify)
                            } catch (error: Throwable) {
                                verificationFailure = error
                            } finally {
                                try { if (pathExistsNoFollow(verify.toPath())) check(verify.delete()) }
                                catch (cleanup: Throwable) {
                                    if (verificationFailure != null) verificationFailure.addSuppressed(cleanup)
                                    else verificationFailure = cleanup
                                }
                            }
                            verificationFailure?.let {
                                throw IOException("Снимок не подтвердил владение ключом отката; журнал сохранён.", it)
                            }
                            journalCipher.deleteKey()
                        }
                    }
                    // The pending marker is the publication boundary. Known artifacts
                    // without it are an interrupted preparation and can be discarded.
                    entries.forEach(Files::delete)
                    GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
                    Files.delete(journalPath)
                    syncParentAfterJournalRemoval()
                } else if (entries.isNotEmpty()) {
                    if (snapshotCleaned) onSnapshotCleaned()
                    throw IOException("В журнале восстановления остались неизвестные данные; они сохранены для проверки.")
                } else {
                    GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
                    Files.delete(journalPath)
                    syncParentAfterJournalRemoval()
                }
            }
            if (snapshotCleaned) onSnapshotCleaned()
            return snapshotCleaned
        }
        if (!Files.isRegularFile(safetyArchive.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            !Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("Файлы отката отсутствуют, заменены ссылками или имеют неверный тип; данные журнала сохранены.")
        }
        val markerVersion = marker.readText(Charsets.UTF_8).trim()
        val encryptedRollback = markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3"
        require(encryptedRollback || markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V2") {
            "Неподдерживаемая версия журнала восстановления; Core заблокирован."
        }
        val decryptedDatabase = if (encryptedRollback) {
            File(app.cacheDir, "glafira-rollback-recovery-${UUID.randomUUID()}.tmp")
        } else null
        val rollbackDatabase = decryptedDatabase ?: safetyDatabase
        var recoveryFailure: Exception? = null
        try {
            // Decrypt and validate the database before applying the safety archive to live files.
            // A missing Keystore key must fail closed without regenerating a key or partially restoring files.
            if (encryptedRollback) rollbackCipherForJournal().decrypt(safetyDatabase, rollbackDatabase)
            taskStore.verifyConsistentSnapshot(rollbackDatabase)
            validatePortableSnapshotDirectoryForRestore()
            BackupArchive.verify(app, safetyArchive, passphrase)
            BackupArchive.restore(app, safetyArchive, passphrase)
            // The rollback archive's files must be durable before SQLite is checkpointed
            // and the committed marker makes this recovery irreversible.
            syncRestoredFiles()
            taskStore.restoreConsistentSnapshot(rollbackDatabase)
            runtimeHooks.pauseForRestore(app)
            checkpointDatabase()
            clearJournal(onSnapshotCleaned = onSnapshotCleaned)
            return true
        } catch (error: Exception) {
            val wrapped = IllegalStateException(
                "Не удалось проверить или восстановить safety snapshot. Core остаётся заблокирован до успешного отката.",
                error
            )
            recoveryFailure = wrapped
            throw wrapped
        } finally {
            val cleanupFailure = runCatching {
                val path = decryptedDatabase?.toPath() ?: return@runCatching
                var firstFailure: Exception? = null
                repeat(2) {
                    if (!pathExistsNoFollow(path)) return@repeat
                    try {
                        Files.deleteIfExists(path)
                    } catch (failure: Exception) {
                        if (firstFailure == null) firstFailure = failure
                        else firstFailure?.addSuppressed(failure)
                    }
                }
                if (pathExistsNoFollow(path)) {
                    throw IOException(
                        "Не удалось удалить расшифрованный снимок отката; Core остаётся заблокирован.",
                        firstFailure
                    )
                }
            }.exceptionOrNull()
            if (cleanupFailure != null) {
                val primary = recoveryFailure
                if (primary != null) {
                    if (primary !== cleanupFailure) primary.addSuppressed(cleanupFailure)
                } else throw cleanupFailure
            }
        }
    }

    /**
     * Commit is made durable before destructive cleanup starts. If cleanup is interrupted,
     * recover() sees COMMITTED_MARKER and resumes cleanup instead of attempting an obsolete rollback.
     * The pending marker and rollback artifacts remain intact until the commit marker is durable.
     */
    private fun clearJournal(
        onCommitted: () -> Unit = {},
        onSnapshotCleaned: () -> Unit = {}
    ) {
        publishCommittedMarker(onCommitted)
        cleanupCommittedJournal(onSnapshotCleaned)
    }

    private fun publishCommittedMarker(onCommitted: () -> Unit = {}) {
        if (committedMarker.exists()) {
            syncDirectory(journal)
            onCommitted()
            return
        }
        val temporary = File(journal, "$COMMITTED_MARKER.tmp")
        FileOutputStream(temporary).use {
            it.write(COMMITTED_VALUE.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        check(temporary.renameTo(committedMarker)) {
            "Не удалось зафиксировать завершение восстановления; журнал сохранён."
        }
        syncDirectory(journal)
        onCommitted()
    }

    /** Idempotent after the durable commit marker; never discards that marker on partial cleanup. */
    private fun cleanupCommittedJournal(
        onSnapshotCleaned: () -> Unit = {},
        snapshotCleanupAlreadyDurable: Boolean = false
    ) {
        require(committedMarker.isFile && committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE) {
            "Некорректная отметка завершения восстановления; журнал сохранён."
        }
        // Validate both rollback artifacts before deleting either one. Missing files are
        // allowed on retries, but directories, links and indeterminate states are not.
        requireSafeJournalEntry(safetyArchive)
        requireSafeJournalEntry(safetyDatabase)
        requireSafeJournalEntry(rollbackKeyAliasMarker)
        val pendingMarkerVersion = if (pathExistsNoFollow(marker.toPath())) {
            if (Files.isSymbolicLink(marker.toPath()) || !Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Маркер восстановления небезопасен; журнал сохранён.")
            }
            marker.readText(Charsets.UTF_8).trim()
        } else null
        if (pendingMarkerVersion != null &&
            pendingMarkerVersion != "GLAFIRA_RESTORE_ROLLBACK_V2" &&
            pendingMarkerVersion != "GLAFIRA_RESTORE_ROLLBACK_V3"
        ) {
            throw IOException("Неподдерживаемая версия маркера восстановления; журнал сохранён.")
        }
        runtimeHooks.beforeCommittedJournalCleanup()
        // Portable Core exports contain decrypted task/result data. Remove a crash-left
        // export before deleting the rollback evidence that makes recovery safe.
        deleteCommittedPortableSnapshot(onSnapshotCleaned, snapshotCleanupAlreadyDurable)
        // V2 never owned a Keystore key. V3 deletes only the exact alias that authenticated
        // its encrypted rollback database. On a committed retry with no pending marker, a
        // leftover alias file is metadata only and must not authorize deleting any key.
        if (pendingMarkerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3") {
            val journalCipher = rollbackCipherForJournal()
            if (journalCipher.keyExists()) {
                if (!Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Снимок V3 отката отсутствует; ключ и журнал сохранены.")
                }
                val verify = File(app.cacheDir, "glafira-committed-rollback-verify-${UUID.randomUUID()}.tmp")
                var verificationFailure: Throwable? = null
                try {
                    journalCipher.decrypt(safetyDatabase, verify)
                    taskStore.verifyConsistentSnapshot(verify)
                } catch (error: Throwable) {
                    verificationFailure = error
                } finally {
                    try { if (pathExistsNoFollow(verify.toPath())) check(verify.delete()) }
                    catch (cleanup: Throwable) {
                        if (verificationFailure != null) verificationFailure.addSuppressed(cleanup)
                        else verificationFailure = cleanup
                    }
                }
                verificationFailure?.let {
                    throw IOException("Снимок не подтвердил владение ключом отката; ключ сохранён.", it)
                }
                journalCipher.deleteKey()
            }
        }
        check(!safetyArchive.exists() || safetyArchive.delete()) {
            "Не удалось удалить архив отката; журнал завершения сохранён."
        }
        check(!safetyDatabase.exists() || safetyDatabase.delete()) {
            "Не удалось удалить снимок отката; журнал завершения сохранён."
        }
        syncDirectory(journal)
        check(!marker.exists() || marker.delete()) {
            "Не удалось удалить маркер восстановления; маркер завершения сохранён."
        }
        syncDirectory(journal)
        val committedPath = committedMarker.toPath()
        val aliasPath = rollbackKeyAliasMarker.toPath()
        val hasUnexpectedJournalEntries = Files.newDirectoryStream(journal.toPath()).use { entries ->
            entries.any { it != committedPath && it != aliasPath }
        }
        if (hasUnexpectedJournalEntries) {
            throw IOException("В журнале восстановления остались неизвестные данные; маркер завершения сохранён.")
        }
        // Retire alias metadata while the durable committed marker still protects retries.
        // If alias cleanup fails, the next recovery must re-enter the committed branch.
        if (pathExistsNoFollow(aliasPath)) {
            requireSafeJournalEntry(rollbackKeyAliasMarker)
            check(Files.deleteIfExists(aliasPath)) { "Не удалось удалить метаданные ключа отката." }
        }
        check(Files.deleteIfExists(committedPath)) { "Не удалось удалить маркер завершения восстановления." }
        try {
            syncDirectory(journal)
            // Non-recursive deletion refuses to remove any unexpected entry. If either the
            // directory removal or parent fsync fails, recreate the durable commit marker.
            runtimeHooks.beforeCommittedJournalDirectoryDelete()
            GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
            Files.delete(journal.toPath())
            syncDirectory(app.noBackupFilesDir)
            GlafiraBackupRecoveryStatus.clearParentDirectorySyncPending(app)
        } catch (cleanupFailure: Exception) {
            try {
                if (!pathExistsNoFollow(journal.toPath())) {
                    check(journal.mkdirs()) { "Не удалось восстановить каталог журнала завершения." }
                    // Persist the recreated journal entry in its parent before publishing
                    // the retry marker inside it.
                    syncDirectory(app.noBackupFilesDir)
                }
                publishCommittedMarker()
            } catch (markerRestoreFailure: Exception) {
                cleanupFailure.addSuppressed(markerRestoreFailure)
                if (!pathExistsNoFollow(journal.toPath())) {
                    try {
                        GlafiraBackupRecoveryStatus.markParentDirectorySyncPending(app)
                    } catch (pendingMarkerFailure: Exception) {
                        if (pendingMarkerFailure !== cleanupFailure) cleanupFailure.addSuppressed(pendingMarkerFailure)
                    }
                }
            }
            throw cleanupFailure
        }
    }

    /** Fsync the filesDir parent after a portable snapshot directory entry changes. */
    private fun syncPortableSnapshotParentDirectory() {
        runtimeHooks.beforePortableSnapshotParentDirectorySync(app.filesDir)
        syncDirectory(app.filesDir)
        runtimeHooks.afterPortableSnapshotParentDirectorySync(app.filesDir)
    }

    /**
     * Best-effort restore-finally cleanup. Delete only the known regular export and remove
     * the directory only when empty; never follow links or recursively delete unknown data.
     */
    private fun cleanupPortableSnapshotPreservingUnexpected() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (!pathExistsNoFollow(directory)) return
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        if (pathExistsNoFollow(export)) {
            if (Files.isSymbolicLink(export) || !Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            Files.delete(export)
            syncDirectory(directory.toFile())
        }
        val empty = Files.newDirectoryStream(directory).use { entries -> !entries.iterator().hasNext() }
        if (!empty) {
            throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные; они сохранены.")
        }
        GlafiraBackupRecoveryStatus.markSnapshotParentDirectorySyncPending(app)
        val snapshotKey = directory.toAbsolutePath().normalize().toString()
        GlafiraBackupRecoveryStatus.beginPortableSnapshotCleanup(app, snapshotKey)
        GlafiraBackupRecoveryStatus.markSnapshotParentDirectorySyncPending(app)
        Files.delete(directory)
        syncPortableSnapshotParentDirectory()
        GlafiraBackupRecoveryStatus.clearSnapshotParentDirectorySyncPending(app)
        GlafiraBackupRecoveryStatus.clearSnapshotParentDirectorySyncPending(app)
    }

    /**
     * Validate the reserved plaintext-export directory before restore mutates installed files.
     * Unknown siblings must fail before BackupArchive.restore can publish any restored state.
     */
    private fun validatePortableSnapshotDirectoryForRestore() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (!pathExistsNoFollow(directory)) return
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        Files.newDirectoryStream(directory).use { entries ->
            for (entry in entries) {
                if (entry != export || Files.isSymbolicLink(entry) ||
                    !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                ) {
                    throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные; восстановление не начато.")
                }
            }
        }
    }

    /**
     * Remove the known plaintext export and its directory after commit, preserving unknown
     * siblings and reporting completion only after the parent directory is durable.
     */
    private fun deleteCommittedPortableSnapshot(
        onSnapshotCleaned: () -> Unit = {},
        snapshotCleanupAlreadyDurable: Boolean = false
    ) {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (!pathExistsNoFollow(directory)) {
            // A same-attempt caller may already have removed and fsynced this directory.
            // A later recovery process must retry the parent fsync after an earlier failure.
            if (!snapshotCleanupAlreadyDurable) syncPortableSnapshotParentDirectory()
            onSnapshotCleaned()
            return
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        val exportExists = pathExistsNoFollow(export)
        if (exportExists && (Files.isSymbolicLink(export) || !Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS))) {
            throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
        }
        if (exportExists) {
            Files.delete(export)
            syncDirectory(directory.toFile())
        }
        val empty = Files.newDirectoryStream(directory).use { entries -> !entries.iterator().hasNext() }
        if (!empty) {
            throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные.")
        }
        GlafiraBackupRecoveryStatus.markSnapshotParentDirectorySyncPending(app)
        Files.delete(directory)
        // Report cleanup only after the parent entry is durable; a failed fsync must
        // remain retryable by the caller's recovery path.
        syncPortableSnapshotParentDirectory()
        GlafiraBackupRecoveryStatus.clearSnapshotParentDirectorySyncPending(app)
        onSnapshotCleaned()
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
        private const val UNVERIFIED_JOURNAL_PREFIX = "glafira-restore-journal-unverified-"
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        fun hasUnmarkedRollbackJournal(context: Context): Boolean {
            val app = context.applicationContext
            val journalPath = File(app.noBackupFilesDir, JOURNAL_DIRECTORY).toPath()
            return try {
                val exists = Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)
                val absent = Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)
                if (!exists && !absent) return true
                if (!exists || absent || Files.isSymbolicLink(journalPath) ||
                    !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)
                ) return false
                val pending = journalPath.resolve(JOURNAL_MARKER)
                val committed = journalPath.resolve(COMMITTED_MARKER)
                if (Files.exists(pending, LinkOption.NOFOLLOW_LINKS) ||
                    Files.exists(committed, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(pending, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(committed, LinkOption.NOFOLLOW_LINKS)
                ) return false
                Files.newDirectoryStream(journalPath).use { entries -> entries.iterator().hasNext() }
            } catch (_: Exception) {
                false
            }
        }

        fun hasInterruptedRestore(context: Context): Boolean =
            GlafiraBackupRecoveryStatus.hasInterruptedRestore(context)
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
