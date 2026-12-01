package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.LinkOption
import java.util.UUID

/** Runtime boundary used by backup maintenance. The production implementation pauses pending delivery and the Core runtime. Only tests that explicitly inject fixture-local hooks bypass those production side effects; tests using the public two-argument constructor still exercise the real pause behavior. */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun beforeCommittedJournalCleanup()
    fun beforePortableSnapshotFinallyCleanup() = Unit
    fun performDirectorySync(directory: File) {
        val fd = android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
    }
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

    suspend fun recover(passphrase: CharArray): Unit = GlafiraCoreMaintenanceGate.withExclusive {
        runtimeHooks.withPaused {
            GlafiraFileMaintenance.withExclusive { synchronized(taskStore) {
                recoverInterruptedRestore(passphrase)
                Unit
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
                    try {
                        val verification = BackupArchive.restore(app, selected, passphrase)
                        completedVerification = verification
                        syncRestoredFiles()
                        portable.restore(snapshot)
                        recoverPendingAfterRestore(app)
                        runtimeHooks.pauseForRestore(app)
                        checkpointDatabase()
                        clearJournal { committedThisAttempt = true }
                        verification
                    } catch (error: Exception) {
                        // If marker publication reached rename but its first directory fsync failed,
                        // recovery below re-syncs this journal before treating it as committed.
                        val commitMarkerNeedsReconfirmation = committedMarker.isFile
                        val cleanupSucceeded = try {
                            recoveryCleanedSnapshot = recoverInterruptedRestore(passphrase) {
                                committedThisAttempt = true
                            }
                            !marker.exists() && !committedMarker.exists()
                        } catch (rollback: Exception) {
                            error.addSuppressed(rollback)
                            false
                        }
                        if (!recoveryCleanedSnapshot) {
                            try {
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
                            completedVerification ?: throw error
                        } else throw error
                    }
                } finally {
                    selected.delete()
                    // Remove only our known plaintext export. Never recursively erase unexpected
                    // entries that appeared in the staging directory during restore cleanup.
                    runCatching {
                        runtimeHooks.beforePortableSnapshotFinallyCleanup()
                        cleanupPortableSnapshotPreservingUnexpected()
                    }
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val directory = File(app.filesDir, ".glafira-core-snapshot")
        if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            cleanupPortableSnapshotPreservingUnexpected()
            if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Каталог переносимого снимка содержит посторонние данные; экспорт остановлен.")
            }
        }
        check(directory.mkdir()) { "Не удалось создать каталог переносимого снимка Core." }
        var createdArchive: File? = null
        var primaryFailure: Exception? = null
        return try {
            portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
            BackupArchive.create(app, passphrase).also { createdArchive = it }
        } catch (error: Exception) {
            primaryFailure = error
            throw error
        } finally {
            try {
                cleanupPortableSnapshotPreservingUnexpected()
                check(Files.notExists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    "Каталог переносимого снимка содержит посторонние данные; резервная копия не считается успешной."
                }
            } catch (cleanupFailure: Exception) {
                val primary = primaryFailure
                if (primary != null) {
                    if (primary !== cleanupFailure) primary.addSuppressed(cleanupFailure)
                } else {
                    // A failed cleanup prevents returning the archive path. Do not orphan
                    // a large, apparently successful backup in cache on each retry.
                    val archive = createdArchive
                    if (archive != null && Files.exists(archive.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        try {
                            check(Files.deleteIfExists(archive.toPath())) {
                                "Не удалось удалить архив после сбоя очистки переносимого снимка."
                            }
                        } catch (archiveCleanupFailure: Exception) {
                            if (cleanupFailure !== archiveCleanupFailure) {
                                cleanupFailure.addSuppressed(archiveCleanupFailure)
                            }
                        }
                    }
                    throw cleanupFailure
                }
            }
        }
    }

    internal fun prepareRollback(passphrase: CharArray) {
        requireSafeJournalDirectory()
        requireSafeJournalEntry(marker)
        requireSafeJournalEntry(committedMarker)
        check(!Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS))
        check(!Files.exists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS))
        if (Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            val allowed = JOURNAL_ENTRY_NAMES
            check(Files.newDirectoryStream(journal.toPath()).use { entries -> entries.all { it.fileName.toString() in allowed } }) {
                "В журнале восстановления обнаружены неизвестные записи."
            }
            check(journal.deleteRecursively())
            syncDirectory(app.noBackupFilesDir)
        }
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
        check(GlafiraCoreBackupCoordinator.cleanupStaleDecryptedRollbackSnapshots(app.cacheDir)) {
            "Не удалось безопасно удалить временный расшифрованный снимок; Core остаётся заблокирован."
        }
    }

    private fun requireSafeJournalEntries() {
        if (Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        Files.newDirectoryStream(journal.toPath()).use { entries ->
            for (entry in entries) {
                val name = entry.fileName.toString()
                if (name !in JOURNAL_ENTRY_NAMES) {
                    throw IOException("В журнале восстановления обнаружены неизвестные данные: $name; Core заблокирован.")
                }
                requireSafeJournalEntry(entry.toFile())
            }
        }
    }

    private fun requireSafeJournalDirectory() {
        if (!isSafeJournalDirectory(journal.toPath())) {
            throw IOException("Обнаружена символическая ссылка или небезопасная запись в журнале восстановления.")
        }
    }

    private fun requireSafeJournalEntry(file: File, required: Boolean = false) {
        val path = file.toPath()
        if (Files.isSymbolicLink(path)) {
            throw IOException("Обнаружена символическая ссылка внутри журнала восстановления: ${file.name}.")
        }
        val exists = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
        val absent = Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
        if (!exists && !absent) throw IOException("Не удалось определить состояние элемента журнала: ${file.name}.")
        if (required && !exists) throw IOException("Отсутствует обязательный элемент журнала: ${file.name}.")
        if (exists && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Элемент журнала не является обычным файлом: ${file.name}.")
        }
    }

    /** Returns true when journal recovery already performed portable-snapshot cleanup. */
    private fun recoverInterruptedRestore(passphrase: CharArray, onCommitted: () -> Unit = {}): Boolean {
        // Validate the journal boundary before touching any recovery artifacts. In particular,
        // a symlinked journal must not cause cleanup to traverse or mutate its target.
        requireSafeJournalDirectory()
        requireSafeJournalEntries()
        requireSafeJournalEntry(marker)
        requireSafeJournalEntry(committedMarker)
        requireSafeJournalEntry(safetyArchive)
        requireSafeJournalEntry(safetyDatabase)
        cleanupStaleDecryptedRollbackSnapshots()
        BackupArchive.cleanupRestoreReplacementTemps(app)
        if (Files.exists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            // Never report a committed restore or begin destructive cleanup based only on
            // the marker's presence: its exact contents are the commit record.
            require(committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE) {
                "Некорректная отметка завершения восстановления; журнал сохранён."
            }
            // Re-sync this exact journal before deleting rollback evidence, including
            // when recovery runs through a newly constructed coordinator.
            syncDirectory(journal)
            onCommitted()
            cleanupCommittedJournal()
            return true
        }
        if (!Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            val journalPath = journal.toPath()
            if (Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                val entries = Files.newDirectoryStream(journalPath).use { stream -> stream.toList() }
                val knownPreparationArtifacts = setOf(
                "database.db",
                "files.glb",
                "$JOURNAL_MARKER.tmp",
                "$COMMITTED_MARKER.tmp",
                "$COMMITTED_MARKER.republish.tmp"
            )
                val onlyKnownRegularFiles = entries.all { entry ->
                    entry.fileName.toString() in knownPreparationArtifacts &&
                        !Files.isSymbolicLink(entry) &&
                        Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                }
                if (entries.isNotEmpty() && onlyKnownRegularFiles) {
                    // The pending marker is the publication boundary. Known rollback
                    // artifacts without it prove preparation was interrupted before live
                    // state could be changed; discard only these exact regular files.
                    entries.forEach(Files::delete)
                    Files.delete(journalPath)
                    syncDirectory(app.noBackupFilesDir)
                } else if (entries.isNotEmpty()) {
                    throw IOException("Журнал восстановления содержит неизвестные данные без маркера; Core заблокирован.")
                } else {
                    Files.delete(journalPath)
                    syncDirectory(app.noBackupFilesDir)
                }
            }
            // An interrupted portable export can leave plaintext staging without a journal.
            // The replacement-temp sweep already ran after journal validation above.
            cleanupPortableSnapshotPreservingUnexpected()
            val snapshotDirectory = File(app.filesDir, ".glafira-core-snapshot").toPath()
            if (Files.exists(snapshotDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("В каталоге переносимого снимка остались неизвестные данные; Core заблокирован.")
            }
            // This path has already completed the portable-snapshot cleanup above.
            // Tell the caller not to repeat the same directory fsync in its fallback.
            return true
        }
        requireSafeJournalEntry(safetyArchive, required = true)
        requireSafeJournalEntry(safetyDatabase, required = true)
        val markerVersion = marker.readText(Charsets.UTF_8).trim()
        val encryptedRollback = markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3"
        require(encryptedRollback || markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V2") {
            "Неподдерживаемая версия журнала восстановления; Core заблокирован."
        }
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
        requireSafeJournalDirectory()
        requireSafeJournalEntry(marker)
        requireSafeJournalEntry(committedMarker)
        val temporary = File(journal, "$COMMITTED_MARKER.tmp")
        requireSafeJournalEntry(temporary)
        if (Files.exists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            require(committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE) {
                "Некорректная отметка завершения восстановления; журнал сохранён."
            }
            syncDirectory(journal)
            onCommitted()
            return
        }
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
    private fun cleanupCommittedJournal() {
        requireSafeJournalDirectory()
        requireSafeJournalEntry(committedMarker, required = true)
        requireSafeJournalEntry(marker)
        requireSafeJournalEntry(safetyArchive)
        requireSafeJournalEntry(safetyDatabase)
        require(committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE) {
            "Некорректная отметка завершения восстановления; журнал сохранён."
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
        // Remove known publication temporaries while the durable commit marker still
        // makes recovery unambiguous. A crash must never leave temp-only journal state.
        listOf(
            File(journal, "$COMMITTED_MARKER.tmp"),
            File(journal, "$COMMITTED_MARKER.republish.tmp")
        ).forEach { temporary ->
            requireSafeJournalEntry(temporary)
            if (Files.exists(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                check(Files.deleteIfExists(temporary.toPath())) {
                    "Не удалось удалить временный маркер завершения восстановления."
                }
            }
        }
        syncDirectory(journal)
        check(committedMarker.delete()) { "Не удалось удалить маркер завершения восстановления." }
        syncDirectory(journal)
        // All rollback evidence and both markers are now durably gone; only empty-directory
        // removal and its parent fsync remain. The restore caller already recorded its commit.
        check(journal.deleteRecursively()) { "Не удалось удалить каталог журнала восстановления." }
        syncDirectory(app.noBackupFilesDir)
    }

    /**
     * Best-effort restore-finally cleanup. Delete only the known regular export and remove
     * the directory only when it is empty; never follow links or recursively delete unknown data.
     */
    private fun cleanupPortableSnapshotPreservingUnexpected() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        val exportReplacement = export.resolveSibling(export.fileName.toString() + ".restore-tmp")
        if (export.parent != directory || exportReplacement.parent != directory) {
            throw IOException("Некорректный путь переносимого снимка Core.")
        }
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            // Retry the parent barrier when a previous directory unlink succeeded but its fsync failed.
            syncDirectory(app.filesDir)
            return
        }
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние каталога переносимого снимка Core.")
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        val exportExists = Files.exists(export, LinkOption.NOFOLLOW_LINKS)
        val exportAbsent = Files.notExists(export, LinkOption.NOFOLLOW_LINKS)
        if (!exportExists && !exportAbsent) throw IOException("Не удалось определить состояние файла снимка Core.")
        val replacementExists = Files.exists(exportReplacement, LinkOption.NOFOLLOW_LINKS)
        val replacementAbsent = Files.notExists(exportReplacement, LinkOption.NOFOLLOW_LINKS)
        if (!replacementExists && !replacementAbsent) throw IOException("Не удалось определить состояние временного файла снимка Core.")
        if (replacementExists) {
            if (!Files.isRegularFile(exportReplacement, LinkOption.NOFOLLOW_LINKS) ||
                Files.isSymbolicLink(exportReplacement)
            ) throw IOException("Временный файл переносимого снимка Core заменён ссылкой или каталогом.")
            Files.delete(exportReplacement)
        }
        if (exportExists) {
            if (!Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(export)) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            Files.delete(export)
        }
        // Retry this barrier even when the export is already absent: an earlier unlink
        // may have succeeded while its directory sync failed.
        syncDirectory(directory.toFile())
        val empty = Files.newDirectoryStream(directory).use { entries -> !entries.iterator().hasNext() }
        if (empty) {
            Files.delete(directory)
            syncDirectory(app.filesDir)
        }
    }

    /** Remove only the known plaintext portable export; preserve unexpected staging data. */
    private fun deleteCommittedPortableSnapshot() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        val exportReplacement = export.resolveSibling(export.fileName.toString() + ".restore-tmp")
        if (export.parent != directory || exportReplacement.parent != directory) {
            throw IOException("Некорректный путь переносимого снимка Core.")
        }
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
            val replacementExists = Files.exists(exportReplacement, LinkOption.NOFOLLOW_LINKS)
            val replacementAbsent = Files.notExists(exportReplacement, LinkOption.NOFOLLOW_LINKS)
            if (!replacementExists && !replacementAbsent) throw IOException("Не удалось определить состояние временного файла снимка Core.")
            if (replacementExists && (!Files.isRegularFile(exportReplacement, LinkOption.NOFOLLOW_LINKS) ||
                Files.isSymbolicLink(exportReplacement))
            ) throw IOException("Временный файл переносимого снимка Core заменён ссылкой или каталогом.")
            if (exportExists && (!Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(export))) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            // Delete the known plaintext export before reporting unexpected siblings. This
            // prevents unrelated staging data from keeping decrypted task/result data on disk.
            if (replacementExists) Files.delete(exportReplacement)
            if (exportExists) Files.delete(export)
            // Always retry the staging-directory barrier before checking unknown siblings.
            syncDirectory(directory.toFile())
            Files.newDirectoryStream(directory).use { entries ->
                for (entry in entries) {
                    throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные.")
                }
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
        runtimeHooks.performDirectorySync(directory)
    }

    companion object {
        private const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
        private const val JOURNAL_DIRECTORY = "glafira-restore-journal"
        private const val JOURNAL_MARKER = "restore.pending"
        private const val COMMITTED_MARKER = "restore.committed"
        private const val COMMITTED_VALUE = "GLAFIRA_RESTORE_COMMITTED_V1"
        private val JOURNAL_ENTRY_NAMES = setOf(
            JOURNAL_MARKER,
            COMMITTED_MARKER,
            "database.db",
            "files.glb",
            "$JOURNAL_MARKER.tmp",
            "$COMMITTED_MARKER.tmp",
            "$COMMITTED_MARKER.republish.tmp"
        )

        private fun isSafeJournalDirectory(path: java.nio.file.Path): Boolean {
            if (Files.isSymbolicLink(path)) return false
            val exists = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
            if (!exists) return Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return false
            return runCatching {
                Files.newDirectoryStream(path).use { entries ->
                    entries.all {
                        it.fileName.toString() in JOURNAL_ENTRY_NAMES &&
                            !Files.isSymbolicLink(it) &&
                            Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS)
                    }
                }
            }.getOrDefault(false)
        }
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        /**
         * Fast fail-closed gate for work holding a Core execution lease. The complete
         * filesystem scan is performed once before replay; maintenance cannot start while
         * this lease is held, and it publishes the journal before mutating restored files.
         */
        fun hasInterruptedRestoreFast(context: Context): Boolean {
            val app = context.applicationContext
            val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY).toPath()
            val snapshot = File(app.filesDir, ".glafira-core-snapshot").toPath()
            val fsyncPending = File(app.filesDir, ".glafira-restore-temp-fsync.pending").toPath()
            val fsyncPendingTemp = File(app.filesDir, ".glafira-restore-temp-fsync.pending.tmp").toPath()
            return try {
                !Files.notExists(journal, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(snapshot, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(fsyncPending, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(fsyncPendingTemp, LinkOption.NOFOLLOW_LINKS)
            } catch (_: Exception) {
                true
            }
        }

        fun hasInterruptedRestore(context: Context): Boolean {
            val app = context.applicationContext
            // Status probes are read-only. Stale plaintext cleanup runs only inside recover()
            // while the Core maintenance lease is held.
            val stale = app.cacheDir.listFiles {
                it.name.startsWith("glafira-rollback-recovery-") && it.name.endsWith(".tmp")
            } ?: return true
            if (stale.any { !Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }) return true
            if (BackupArchive.hasRestoreReplacementTemps(app)) return true
            val snapshot = File(app.filesDir, ".glafira-core-snapshot").toPath()
            if (Files.exists(snapshot, LinkOption.NOFOLLOW_LINKS)) return true
            if (!Files.notExists(snapshot, LinkOption.NOFOLLOW_LINKS)) return true
            val journalPath = File(app.noBackupFilesDir, JOURNAL_DIRECTORY).toPath()
            // The journal path itself is the recovery boundary, including an empty directory
            // left after marker removal but before its parent fsync/rmdir. A single no-follow
            // attribute read avoids reopening the directory and treats every indeterminate I/O
            // result as blocked rather than allowing dispatch to escape recovery.
            return try {
                val fsyncPending = File(app.filesDir, ".glafira-restore-temp-fsync.pending").toPath()
                val fsyncPendingTemp = File(app.filesDir, ".glafira-restore-temp-fsync.pending.tmp").toPath()
                if (!Files.notExists(fsyncPending, LinkOption.NOFOLLOW_LINKS) ||
                    !Files.notExists(fsyncPendingTemp, LinkOption.NOFOLLOW_LINKS)
                ) return true
                Files.readAttributes(
                    journalPath,
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS
                )
                true
            } catch (_: NoSuchFileException) {
                false
            } catch (_: Exception) {
                true
            }
        }

        private fun cleanupStaleDecryptedRollbackSnapshots(cacheDir: File): Boolean {
            val matches = cacheDir.listFiles {
                it.name.startsWith("glafira-rollback-recovery-") && it.name.endsWith(".tmp")
            } ?: return false
            var allRemoved = true
            // Stable order makes cleanup behavior deterministic: a blocked directory
            // must not prevent later independently-owned plaintext files from being removed.
            matches.sortedBy { it.name }.forEach { file ->
                val removed = runCatching {
                    val path = file.toPath()
                    when {
                        Files.isSymbolicLink(path) -> {
                            Files.deleteIfExists(path)
                            true
                        }
                        Files.notExists(path, LinkOption.NOFOLLOW_LINKS) -> true
                        Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> {
                            // Recovery may have removed the entry after this status probe.
                            // deleteIfExists treats that race as successful cleanup.
                            Files.deleteIfExists(path)
                            true
                        }
                        Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> {
                            val empty = Files.newDirectoryStream(path).use { !it.iterator().hasNext() }
                            if (empty) Files.deleteIfExists(path)
                            empty
                        }
                        else -> false
                    }
                }.getOrDefault(false)
                if (!removed) allRemoved = false
            }
            return allRemoved
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
