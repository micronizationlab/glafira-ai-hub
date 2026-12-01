package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

/** Runtime boundary used by backup maintenance. The production implementation pauses pending delivery and the Core runtime. Only tests that explicitly inject fixture-local hooks bypass those production side effects; tests using the public two-argument constructor still exercise the real pause behavior. */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun beforeCommittedJournalCleanup()
    fun beforeRollbackJournalReservation() = Unit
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
                    journalPath, java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS
                ).fileKey() ?: throw IOException("Markerless rollback journal identity is unavailable.")
                val preserved = File(
                    app.noBackupFilesDir,
                    "$UNVERIFIED_JOURNAL_PREFIX${UUID.randomUUID()}"
                )
                check(Files.notExists(preserved.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    "The owner-review journal destination already exists."
                }
                // Do not replace a destination. The move stays within noBackupFilesDir;
                // all original entries remain together for later manual inspection.
                Files.move(journalPath, preserved.toPath())
                val preservedKey = Files.readAttributes(
                    preserved.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
                ).fileKey()
                check(preservedKey == originalKey && Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                    "The markerless journal was not moved intact; preserve both paths for owner review."
                }
                syncDirectory(app.noBackupFilesDir)
                // Once the ambiguous journal is safely quarantined, remove only verified
                // regular plaintext recovery temps. Unsafe links remain and keep Core blocked.
                cleanupStaleDecryptedRollbackSnapshots()
                preserved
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
                            recoveryCleanedSnapshot = recoverInterruptedRestore(passphrase) { committedThisAttempt = true }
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
                            val verified = completedVerification ?: throw error
                            val journalExists = Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
                            val journalAbsent = Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
                            val recoveryPending = journalExists || !journalAbsent
                            if (recoveryPending) verified.copy(recoveryRequired = true) else verified
                        } else throw error
                    }
                } catch (error: Exception) {
                    // Rejecting an archive before rollback preparation must not leave a
                    // recognized decrypted portable export behind. The cleanup routine
                    // removes only the known export and preserves unknown siblings.
                    try {
                        deleteCommittedPortableSnapshot()
                    } catch (cleanup: Exception) {
                        error.addSuppressed(cleanup)
                    }
                    throw error
                } finally {
                    selected.delete()
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val directory = File(app.filesDir, ".glafira-core-snapshot")
        if (directory.exists()) check(directory.deleteRecursively())
        check(directory.mkdirs())
        return try {
            portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
            BackupArchive.create(app, passphrase)
        } finally { directory.deleteRecursively() }
    }

    internal fun prepareRollback(passphrase: CharArray) {
        val journalPath = journal.toPath()
        check(Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            "Refusing to replace an existing or indeterminate rollback journal."
        }
        val staging = File(app.noBackupFilesDir, "$ROLLBACK_STAGING_PREFIX${UUID.randomUUID()}")
        check(staging.mkdir()) { "Could not exclusively create rollback journal staging directory." }
        val stagedDatabase = File(staging, "database.db")
        val stagedArchive = File(staging, "files.glb")
        val stagedMarker = File(staging, JOURNAL_MARKER)
        try {
            synchronized(taskStore) {
                val consistentDatabase = taskStore.prepareConsistentSnapshotSource()
                sync(consistentDatabase)
                rollbackCipher.encrypt(consistentDatabase, stagedDatabase)
            }
            sync(stagedDatabase)
            val archive = BackupArchive.create(app, passphrase)
            try { archive.copyTo(stagedArchive, overwrite = false); sync(stagedArchive) }
            finally { archive.delete() }
            val pendingMarker = File(staging, "$JOURNAL_MARKER.tmp")
            FileOutputStream(pendingMarker).use {
                it.write("GLAFIRA_RESTORE_ROLLBACK_V3".toByteArray(Charsets.UTF_8)); it.fd.sync()
            }
            check(pendingMarker.renameTo(stagedMarker))
            syncDirectory(staging)
            // Reserve the active journal path with an exclusive mkdir. Unlike ATOMIC_MOVE,
            // createDirectory is guaranteed not to replace a concurrently-created empty directory.
            // If a crash occurs during publication, the markerless partial journal is preserved
            // and offered to the owner for explicit quarantine rather than silently discarded.
            runtimeHooks.beforeRollbackJournalReservation()
            Files.createDirectory(journalPath)
            Files.move(stagedDatabase.toPath(), safetyDatabase.toPath())
            Files.move(stagedArchive.toPath(), safetyArchive.toPath())
            Files.move(stagedMarker.toPath(), marker.toPath())
            syncDirectory(journal)
            check(Files.deleteIfExists(staging.toPath())) {
                "Could not remove the empty rollback staging directory after publication."
            }
            syncDirectory(app.noBackupFilesDir)
        } catch (error: Exception) {
            if (Files.exists(staging.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                Files.isDirectory(staging.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(staging.toPath())
            ) {
                try {
                    cleanupOneAbandonedRollbackStagingDirectory(staging)
                } catch (cleanup: Exception) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        }
    }

    private fun cleanupOneAbandonedRollbackStagingDirectory(staging: File) {
        val prefix = ROLLBACK_STAGING_PREFIX
        val runId = staging.name.removePrefix(prefix)
        val parsed = runCatching { UUID.fromString(runId) }.getOrNull()
        check(staging.name.startsWith(prefix) && parsed?.toString() == runId) {
            "Refusing to clean a non-canonical rollback staging directory."
        }
        val allowedNames = setOf("database.db", "files.glb", "$JOURNAL_MARKER.tmp", JOURNAL_MARKER)
        val entries = staging.listFiles() ?: throw IOException("Could not inspect rollback staging directory.")
        entries.forEach { entry ->
            check(entry.name in allowedNames &&
                Files.isRegularFile(entry.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(entry.toPath())
            ) { "Unknown or unsafe rollback staging entry was preserved: ${entry.name}" }
        }
        entries.forEach { entry ->
            check(Files.deleteIfExists(entry.toPath())) { "Could not remove rollback staging entry: ${entry.name}" }
        }
        check(Files.deleteIfExists(staging.toPath())) { "Could not remove abandoned rollback staging directory." }
        syncDirectory(app.noBackupFilesDir)
    }

    private fun cleanupAbandonedRollbackStagingDirectories() {
        val candidates = app.noBackupFilesDir.listFiles { file ->
            file.name.startsWith(ROLLBACK_STAGING_PREFIX)
        } ?: throw IOException("Could not inspect no-backup directory for abandoned rollback staging.")
        candidates.forEach { staging ->
            check(Files.isDirectory(staging.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(staging.toPath())
            ) { "Unsafe rollback staging path was preserved: ${staging.name}" }
            cleanupOneAbandonedRollbackStagingDirectory(staging)
        }
    }

    private fun cleanupStaleDecryptedRollbackSnapshots() {
        val stale = app.cacheDir.listFiles { file ->
            file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
        } ?: throw IOException("Could not inspect cache directory for stale decrypted rollback snapshots.")
        stale.forEach { file ->
            val path = file.toPath()
            val exists = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
            val absent = Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
            if (!exists && !absent) {
                throw IOException("Cannot determine stale rollback snapshot state; Core remains blocked.")
            }
            if (exists) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
                    throw IOException("Unsafe stale rollback snapshot path was preserved; Core remains blocked.")
                }
                if (!Files.deleteIfExists(path)) {
                    throw IOException("Could not remove stale decrypted rollback snapshot; Core remains blocked.")
                }
            }
        }
    }

    /** Returns true when journal recovery already performed portable-snapshot cleanup. */
    private fun recoverInterruptedRestore(passphrase: CharArray, onCommitted: () -> Unit = {}): Boolean {
        if (Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            cleanupAbandonedRollbackStagingDirectories()
        }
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
            val journalAbsent = Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
            if (!journalExists && !journalAbsent) {
                throw IOException("Не удалось достоверно определить состояние журнала восстановления; очистка остановлена.")
            }
            if (journalExists) {
                require(
                    Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isSymbolicLink(journal.toPath())
                ) {
                    "Некорректный каталог журнала восстановления; он сохранён."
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
            // An empty/absent active journal is confirmed before both staging and plaintext-temp cleanup.
            cleanupAbandonedRollbackStagingDirectories()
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
        // Safe marker types/version and regular journal artifacts authorize cleanup here; payload verification follows below.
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
    private fun cleanupCommittedJournal() {
        require(committedMarker.isFile && committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE) {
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
            val hasUnknownSibling = Files.newDirectoryStream(directory).use { entries ->
                entries.any { entry -> entry.toAbsolutePath().normalize() != export }
            }
            // Remove the recognized plaintext export, but keep rollback evidence until
            // every sibling in this owned staging directory is accounted for. An unknown
            // sibling is preserved and blocks journal cleanup so the owner can inspect it.
            if (exportExists) Files.delete(export)
            if (hasUnknownSibling) {
                throw IOException("В каталоге переносимого снимка Core остались неизвестные данные; журнал восстановления сохранён.")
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
        private const val ROLLBACK_STAGING_PREFIX = ".glafira-restore-journal-staging-"
        private const val UNVERIFIED_JOURNAL_PREFIX = "glafira-restore-journal-unverified-"
        private const val JOURNAL_MARKER = "restore.pending"
        private const val COMMITTED_MARKER = "restore.committed"
        private const val COMMITTED_VALUE = "GLAFIRA_RESTORE_COMMITTED_V1"
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        fun hasUnmarkedRollbackJournal(context: Context): Boolean {
            val app = context.applicationContext
            val journalPath = File(app.noBackupFilesDir, JOURNAL_DIRECTORY).toPath()
            val exists = Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)
            val absent = Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)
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
            return try {
                Files.newDirectoryStream(journalPath).use { entries -> entries.iterator().hasNext() }
            } catch (_: IOException) {
                false
            } catch (_: DirectoryIteratorException) {
                false
            }
        }

        fun hasInterruptedRestore(context: Context): Boolean {
            val app = context.applicationContext
            val journalPath = File(app.noBackupFilesDir, JOURNAL_DIRECTORY).toPath()
            val journalExists = Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)
            val journalAbsent = Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)
            // Indeterminate state, links, and non-directory journal paths must expose recovery.
            if (!journalExists && !journalAbsent) return true
            if (journalExists) {
                if (!Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS) ||
                    Files.isSymbolicLink(journalPath)
                ) return true
                // An empty journal contains no rollback evidence and must not force an owner
                // password prompt. Recovery/create can safely remove this empty directory.
                val hasEntries = try {
                    Files.newDirectoryStream(journalPath).use { entries -> entries.iterator().hasNext() }
                } catch (_: IOException) {
                    return true
                } catch (_: DirectoryIteratorException) {
                    return true
                }
                if (hasEntries) return true
            }
            val stale = app.cacheDir.listFiles { file ->
                file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
            } ?: return true
            // Any stale path, including a dangling symlink, requires explicit recovery.
            // The probe is read-only; only the recovery action may remove verified regular files.
            return stale.isNotEmpty()
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
