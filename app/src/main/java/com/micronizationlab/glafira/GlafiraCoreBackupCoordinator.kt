package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Runtime boundary used by backup maintenance. The production implementation pauses pending delivery and the Core runtime. Only tests that explicitly inject fixture-local hooks bypass those production side effects; tests using the public two-argument constructor still exercise the real pause behavior. */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun safePreferencesFile(context: Context): File =
        File(context.applicationInfo.dataDir, "shared_prefs/glafira_prefs.xml")
    fun beforeCommittedJournalCleanup()
    fun beforeDirectorySync(directory: File) = Unit
    fun afterDirectorySync(directory: File) = Unit
    fun afterPartialCommittedMarkerTempDeleted() = Unit
    fun afterCompleteCommittedMarkerTempSynced() = Unit
    fun afterCleanupPendingMarkerUnlinked() = Unit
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
    private val cleanupPendingMarker get() = File(app.noBackupFilesDir, CLEANUP_PENDING_MARKER)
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
                // Commit state is local to this restore attempt; a prior cleanup failure must
                // never make a later rollback look like a successful restore.
                var committedThisAttempt = false
                val selected = File(app.cacheDir, "glafira-selected-${UUID.randomUUID()}.glb")
                try {
                    // Include initial journal recovery in the guarded try so a failure before
                    // the selected archive transaction still attempts known plaintext cleanup.
                    recoverInterruptedRestore(passphrase)
                    require(archive.isFile && archive.length() in 1..MAX_ARCHIVE_BYTES)
                    archive.inputStream().use { input -> selected.outputStream().use { output ->
                        BackupArchive.copyBounded(input, output)
                    } }
                    val snapshot = BackupArchive.withVerifiedEntry(app, selected, passphrase, GlafiraPortableCoreSnapshot.PATH) { entry, _ ->
                        portable.readVerified(entry).also(portable::checkRestoreSupported)
                    }
                    prepareRollback(passphrase)
                    var completedVerification: BackupVerification? = null
                    try {
                        val restoreResult = BackupArchive.restoreWithChangedPaths(app, selected, passphrase, runtimeHooks.safePreferencesFile(app))
                        val verification = restoreResult.verification
                        completedVerification = verification
                        syncRestoredFiles(restoreResult.changedPaths)
                        portable.restore(snapshot)
                        recoverPendingAfterRestore(app)
                        runtimeHooks.pauseForRestore(app)
                        checkpointDatabase()
                        clearJournal { committedThisAttempt = true }
                        verification
                    } catch (error: Throwable) {
                        // If marker publication reached rename but its first directory fsync failed,
                        // recovery below re-syncs this journal before treating it as committed.
                        val commitMarkerNeedsReconfirmation = committedMarker.isFile
                        var fatalRecoveryFailure: Error? = null
                        var cancellationRecoveryFailure: CancellationException? = null
                        val cleanupSucceeded = try {
                            recoverInterruptedRestore(passphrase) { committedThisAttempt = true }
                            !marker.exists() && !committedMarker.exists()
                        } catch (rollback: Throwable) {
                            error.addSuppressed(rollback)
                            if (rollback is Error) fatalRecoveryFailure = rollback
                            if (rollback is CancellationException) cancellationRecoveryFailure = rollback
                            false
                        }
                        // Fatal errors and cancellation are never converted into a successful
                        // restore result, even when the committed data itself is already durable.
                        if (error is Error) throw error
                        fatalRecoveryFailure?.let { throw it }
                        if (error is CancellationException) throw error
                        cancellationRecoveryFailure?.let { throw it }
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
                            val recoveryPending = !cleanupSucceeded || marker.isFile || committedMarker.isFile
                            if (recoveryPending) {
                                // A cleanup hook or final fsync can fail before the guarded export
                                // deletion runs. Always make one last no-follow attempt; never let
                                // that secondary failure replace the original restore outcome.
                                try {
                                    deleteCommittedPortableSnapshot()
                                } catch (cleanup: Throwable) {
                                    if (cleanup is Error || cleanup is CancellationException) {
                                        cleanup.addSuppressed(error)
                                        throw cleanup
                                    }
                                    error.addSuppressed(cleanup)
                                }
                                verified.copy(recoveryRequired = true)
                            } else verified
                        } else throw error
                    }
                } catch (error: Throwable) {
                    // Early archive rejection and verification failures can happen before the
                    // inner restore/rollback transaction starts. Still remove the known plaintext
                    // export without deleting unrelated staging entries or masking the error.
                    try {
                        deleteCommittedPortableSnapshot()
                    } catch (cleanup: Throwable) {
                        if (cleanup is Error || cleanup is CancellationException) {
                            cleanup.addSuppressed(error)
                            throw cleanup
                        }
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
        deleteCommittedPortableSnapshot(rejectUnexpectedEntries = true)
        val stagingPath = directory.toPath()
        if (Files.exists(stagingPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка содержит посторонние данные; резервное копирование остановлено.")
        }
        if (!Files.notExists(stagingPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние каталога переносимого снимка; резервное копирование остановлено.")
        }
        check(directory.mkdirs())
        var creationFailure: Throwable? = null
        var createdArchive: File? = null
        try {
            portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
            return BackupArchive.create(app, passphrase).also { createdArchive = it }
        } catch (error: Throwable) {
            creationFailure = error
            throw error
        } finally {
            try {
                deleteCommittedPortableSnapshot(rejectUnexpectedEntries = true)
            } catch (cleanup: Throwable) {
                if (creationFailure != null) creationFailure.addSuppressed(cleanup)
                else {
                    val completedArchive = createdArchive
                    if (completedArchive != null) {
                        var archiveMayRemain = false
                        try {
                            archiveMayRemain = completedArchive.exists() && !completedArchive.delete()
                        } catch (archiveCleanupFailure: Throwable) {
                            archiveMayRemain = true
                            cleanup.addSuppressed(archiveCleanupFailure)
                        }
                        if (archiveMayRemain) {
                            throw IOException(
                                "Очистка staging не удалась; созданный зашифрованный архив может остаться по пути ${completedArchive.absolutePath}.",
                                cleanup
                            )
                        }
                    }
                    throw cleanup
                }
            }
        }
    }

    internal fun prepareRollback(passphrase: CharArray) {
        check(pathPresenceNoFollow(cleanupPendingMarker.toPath()) == PathPresence.ABSENT) {
            "Очистка предыдущего восстановления ещё не завершена; новый откат не создаётся."
        }
        when (pathPresenceNoFollow(journal.toPath())) {
            PathPresence.ABSENT -> Unit
            PathPresence.PRESENT -> throw IllegalStateException(
                "Журнал предыдущего восстановления уже существует; сначала завершите восстановление."
            )
            PathPresence.UNKNOWN -> throw IOException(
                "Не удалось проверить каталог предыдущего журнала; Core заблокирован."
            )
        }
        cleanupStaleRollbackJournalPreparations()
        val staging = File(app.noBackupFilesDir, ".$JOURNAL_DIRECTORY.preparing-${UUID.randomUUID()}")
        check(staging.mkdir()) { "Не удалось эксклюзивно создать staging-каталог журнала восстановления." }
        try {
            val ownerMarker = File(staging, PREPARATION_OWNER_MARKER)
            val ownerMarkerTemp = File(staging, PREPARATION_OWNER_TEMP_MARKER)
            check(!Files.exists(ownerMarker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "Запись владельца staging-каталога уже существует."
            }
            check(ownerMarkerTemp.createNewFile()) { "Не удалось эксклюзивно создать временную запись владельца." }
            FileOutputStream(ownerMarkerTemp, false).use { output ->
                output.write(PREPARATION_OWNER_VALUE.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(ownerMarkerTemp.toPath(), ownerMarker.toPath(), StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(staging)
            syncDirectory(app.noBackupFilesDir)

            val stagedDatabase = File(staging, "database.db")
            val stagedArchive = File(staging, "files.glb")
            synchronized(taskStore) {
                val consistentDatabase = taskStore.prepareConsistentSnapshotSource()
                sync(consistentDatabase)
                rollbackCipher.encrypt(consistentDatabase, stagedDatabase)
            }
            sync(stagedDatabase)
            val archive = BackupArchive.create(app, passphrase)
            try { archive.copyTo(stagedArchive, overwrite = false); sync(stagedArchive) }
            finally { archive.delete() }

            val aliasFile = File(staging, ROLLBACK_KEY_ALIAS_FILE)
            FileOutputStream(aliasFile, false).use { output ->
                output.write(rollbackCipher.keyAlias.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            val pendingMarker = File(staging, JOURNAL_MARKER)
            FileOutputStream(pendingMarker, false).use { output ->
                output.write("GLAFIRA_RESTORE_ROLLBACK_V3".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            syncDirectory(staging)
            check(staging.renameTo(journal)) {
                "Не удалось атомарно опубликовать полный журнал восстановления."
            }
            syncDirectory(app.noBackupFilesDir)
        } catch (error: Throwable) {
            if (pathPresenceNoFollow(staging.toPath()) == PathPresence.PRESENT) {
                try {
                    deleteOwnedRollbackPreparation(staging)
                } catch (cleanup: Throwable) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        }
    }

    private fun cleanupStaleRollbackJournalPreparations() {
        val parent = app.noBackupFilesDir
        val candidates = parent.listFiles { file ->
            file.name.startsWith(".$JOURNAL_DIRECTORY.preparing-")
        } ?: throw IOException("Не удалось просмотреть незавершённые staging-каталоги журнала.")
        candidates.forEach(::deleteOwnedRollbackPreparation)
    }

    private fun deleteOwnedRollbackPreparation(staging: File) {
        val root = staging.toPath()
        val prefix = ".$JOURNAL_DIRECTORY.preparing-"
        val suffix = staging.name.removePrefix(prefix)
        val parsedRunId = runCatching { UUID.fromString(suffix) }.getOrNull()
        if (!staging.name.startsWith(prefix) || parsedRunId == null || parsedRunId.toString() != suffix) {
            throw IOException("Имя staging-каталога не содержит канонический UUID; очистка остановлена.")
        }
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Нельзя удалить небезопасный staging-каталог журнала.")
        }
        val owner = File(staging, PREPARATION_OWNER_MARKER)
        val ownerTemp = File(staging, PREPARATION_OWNER_TEMP_MARKER)
        val entries = Files.newDirectoryStream(root).use { stream -> stream.toList().sortedBy { it.fileName.toString() } }
        when (pathPresenceNoFollow(owner.toPath())) {
            PathPresence.PRESENT -> {
                if (Files.isSymbolicLink(owner.toPath()) ||
                    !Files.isRegularFile(owner.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    !markerMatches(owner, PREPARATION_OWNER_VALUE)
                ) throw IOException("Staging-каталог не имеет действительной записи владельца.")
                val allowed = setOf(
                    PREPARATION_OWNER_MARKER,
                    "database.db",
                    "files.glb",
                    ROLLBACK_KEY_ALIAS_FILE,
                    LEGACY_ROLLBACK_KEY_ALIAS_FILE,
                    JOURNAL_MARKER
                )
                for (entry in entries) {
                    val name = entry.fileName.toString()
                    if (name !in allowed) {
                        throw IOException("Staging-каталог содержит неизвестные данные; очистка остановлена: $name")
                    }
                    val attributes = Files.readAttributes(entry, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    if (!attributes.isRegularFile || attributes.isSymbolicLink) {
                        throw IOException("Staging-каталог содержит небезопасный объект; очистка остановлена: $name")
                    }
                }
            }
            PathPresence.ABSENT -> {
                // Before atomic publication, only an empty directory or its single
                // run-scoped temporary owner marker can exist. Never delete other data.
                if (entries.isNotEmpty()) {
                    if (entries.size != 1 || entries.single().fileName.toString() != PREPARATION_OWNER_TEMP_MARKER) {
                        throw IOException("Невладелец staging-каталог содержит данные; сохранён для проверки.")
                    }
                    val attributes = Files.readAttributes(
                        ownerTemp.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
                    )
                    if (!attributes.isRegularFile || attributes.isSymbolicLink) {
                        throw IOException("Временная запись владельца staging-каталога небезопасна.")
                    }
                    Files.delete(ownerTemp.toPath())
                    syncDirectory(staging)
                }
            }
            PathPresence.UNKNOWN -> throw IOException("Не удалось проверить запись владельца staging-каталога.")
        }
        // The staging directory is flat and every entry has been validated before
        // deletion starts, so directory iteration order cannot cause partial cleanup.
        for (entry in entries.asReversed()) {
            if (Files.exists(entry, LinkOption.NOFOLLOW_LINKS)) Files.delete(entry)
        }
        syncDirectory(staging)
        Files.delete(root)
        syncDirectory(app.noBackupFilesDir)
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

    private fun recoverInterruptedRestore(passphrase: CharArray, onCommitted: () -> Unit = {}) {
        cleanupStaleDecryptedRollbackSnapshots()
        val cleanupPendingExists = when (pathPresenceNoFollow(cleanupPendingMarker.toPath())) {
            PathPresence.PRESENT -> true
            PathPresence.ABSENT -> false
            PathPresence.UNKNOWN -> throw IOException(
                "Не удалось определить состояние маркера незавершённой очистки; Core заблокирован."
            )
        }
        val journalExistsForProbe = when (pathPresenceNoFollow(journal.toPath())) {
            PathPresence.PRESENT -> true
            PathPresence.ABSENT -> false
            PathPresence.UNKNOWN -> throw IOException(
                "Не удалось определить состояние каталога журнала восстановления; Core заблокирован."
            )
        }
        val journalPath = journal.toPath()
        if (journalExistsForProbe &&
            (Files.isSymbolicLink(journalPath) || !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS))
        ) throw IOException("Каталог журнала восстановления небезопасен; Core заблокирован.")
        if (cleanupPendingExists) ensureCleanupPendingMarker()
        if (!journalExistsForProbe && cleanupPendingExists) {
            clearCleanupPendingMarker()
            return
        }
        if (cleanupPendingExists && journalExistsForProbe) {
            val committedPresence = pathPresenceNoFollow(committedMarker.toPath())
            val pendingPresence = pathPresenceNoFollow(marker.toPath())
            if (committedPresence == PathPresence.UNKNOWN || pendingPresence == PathPresence.UNKNOWN) {
                throw IOException("Не удалось проверить маркеры журнала перед восстановлением committed-состояния.")
            }
            if (committedPresence == PathPresence.ABSENT && pendingPresence == PathPresence.ABSENT) {
                republishCommittedMarkerAfterCleanupFailure()
            }
        }
        val committedPath = committedMarker.toPath()
        val committedExists = Files.exists(committedPath, LinkOption.NOFOLLOW_LINKS)
        if (!committedExists && !Files.notExists(committedPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние committed-маркера; Core заблокирован.")
        }
        if (committedExists) {
            validateCommittedMarker()
            // Re-sync this exact journal before deleting rollback evidence, including
            // when recovery runs through a newly constructed coordinator.
            syncDirectory(journal)
            onCommitted()
            cleanupCommittedJournal()
            return
        }
        val pendingPath = marker.toPath()
        val pendingExists = Files.exists(pendingPath, LinkOption.NOFOLLOW_LINKS)
        if (!pendingExists && !Files.notExists(pendingPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние pending-маркера; Core заблокирован.")
        }
        if (!pendingExists) {
            // A markerless empty directory can remain after a process stops between
            // directory creation and marker publication. Remove only that exact empty
            // directory; unknown contents are evidence and must keep recovery blocked.
            val hasUnexpectedEntries = Files.newDirectoryStream(journalPath).use { entries ->
                entries.iterator().hasNext()
            }
            if (hasUnexpectedEntries) {
                throw IOException("Журнал без маркера содержит неизвестные данные; Core заблокирован.")
            }
            check(Files.deleteIfExists(journalPath)) {
                "Не удалось удалить пустой каталог незавершённого журнала восстановления."
            }
            syncDirectory(app.noBackupFilesDir)
            return
        }
        if (Files.isSymbolicLink(pendingPath) ||
            !Files.isRegularFile(pendingPath, LinkOption.NOFOLLOW_LINKS)
        ) throw IOException("Pending-маркер небезопасен; Core заблокирован.")
        require(safetyArchive.isFile && safetyDatabase.isFile) { "Повреждён журнал восстановления; Core заблокирован." }
        val markerVersion = readBoundedMarker(
            marker,
            "GLAFIRA_RESTORE_ROLLBACK_V3".toByteArray(Charsets.UTF_8).size
        )?.trim() ?: throw IOException("Pending-маркер восстановления слишком велик или не читается; Core заблокирован.")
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
            if (encryptedRollback) rollbackCipherForJournal().decrypt(safetyDatabase, rollbackDatabase)
            taskStore.verifyConsistentSnapshot(rollbackDatabase)
            BackupArchive.verify(app, safetyArchive, passphrase)
            val rollbackResult = BackupArchive.restoreWithChangedPaths(app, safetyArchive, passphrase, runtimeHooks.safePreferencesFile(app))
            // Only files and preferences mutated by this archive are synced. Unrelated
            // read-only app files are never opened for append during restore or rollback.
            syncRestoredFiles(rollbackResult.changedPaths)
            taskStore.restoreConsistentSnapshot(rollbackDatabase)
            runtimeHooks.pauseForRestore(app)
            checkpointDatabase()
            clearJournal()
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

    /** Read only the expected sentinel length plus one byte; never load an untrusted marker wholesale. */
    private fun markerMatches(file: File, expected: String): Boolean {
        val expectedBytes = expected.toByteArray(Charsets.UTF_8)
        return Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
            // Accept the historical LF and CRLF writers, but reject every other suffix
            // and read one extra byte so oversized markers cannot masquerade as valid.
            val actual = ByteArray(expectedBytes.size + 3)
            var count = 0
            while (count < actual.size) {
                val read = input.read(actual, count, actual.size - count)
                if (read < 0) break
                if (read > 0) count += read
            }
            if (count < expectedBytes.size || count > expectedBytes.size + 2) return@use false
            if (!expectedBytes.indices.all { actual[it] == expectedBytes[it] }) return@use false
            when (count - expectedBytes.size) {
                0 -> true
                1 -> actual[expectedBytes.size] == '\n'.code.toByte()
                2 -> actual[expectedBytes.size] == '\r'.code.toByte() &&
                    actual[expectedBytes.size + 1] == '\n'.code.toByte()
                else -> false
            }
        }
    }

    private fun readBoundedMarker(file: File, maximumBytes: Int): String? {
        // Accept historical LF/CRLF writers without permitting unbounded marker reads.
        val bytes = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(maximumBytes + 3)
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read < 0) break
                if (read > 0) count += read
            }
            if (count > maximumBytes + 2) return null
            buffer.copyOf(count)
        }
        if (bytes.size > maximumBytes &&
            bytes.copyOfRange(maximumBytes, bytes.size).any { it != 0x0A.toByte() && it != 0x0D.toByte() }
        ) return null
        return bytes.toString(Charsets.UTF_8)
    }

    private fun validateCommittedMarker() {
        val path = committedMarker.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(path) ||
            !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ||
            !markerMatches(committedMarker, COMMITTED_VALUE)
        ) throw IOException("Committed-маркер небезопасен или повреждён; журнал сохранён.")
    }

    private fun publishCommittedMarker(onCommitted: () -> Unit = {}) {
        val committedPath = committedMarker.toPath()
        if (Files.exists(committedPath, LinkOption.NOFOLLOW_LINKS)) {
            validateCommittedMarker()
            syncDirectory(journal)
            onCommitted()
            return
        }
        if (!Files.notExists(committedPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние committed-маркера; журнал сохранён.")
        }
        val temporary = File(journal, "$COMMITTED_MARKER.tmp")
        val temporaryPath = temporary.toPath()
        if (Files.exists(temporaryPath, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(temporaryPath) ||
                !Files.isRegularFile(temporaryPath, LinkOption.NOFOLLOW_LINKS)
            ) throw IOException("Временный committed-маркер небезопасен; журнал сохранён.")
            if (!markerMatches(temporary, COMMITTED_VALUE)) {
                check(Files.deleteIfExists(temporaryPath)) {
                    "Не удалось удалить неполный временный committed-маркер."
                }
                syncDirectory(journal)
                runtimeHooks.afterPartialCommittedMarkerTempDeleted()
            } else {
                // A previous write may have completed before its first fd.sync failed.
                // Re-sync the existing bytes before making this marker authoritative.
                FileOutputStream(temporary, true).use { it.fd.sync() }
                runtimeHooks.afterCompleteCommittedMarkerTempSynced()
                check(temporary.renameTo(committedMarker)) {
                    "Не удалось завершить публикацию committed-маркера."
                }
                syncDirectory(journal)
                onCommitted()
                return
            }
        }
        check(temporary.createNewFile()) { "Не удалось эксклюзивно создать временный committed-маркер." }
        FileOutputStream(temporary, false).use {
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
        validateCommittedMarker()
        runtimeHooks.beforeCommittedJournalCleanup()
        // This external marker is durable before the journal is unlinked. If the journal's
        // final parent fsync or marker republication fails, the launch gate still sees
        // cleanup work and a fresh coordinator can complete the missing parent barrier.
        ensureCleanupPendingMarker()
        // Portable Core exports contain decrypted task/result data. Remove a crash-left
        // export before deleting the rollback evidence that makes recovery safe.
        deleteCommittedPortableSnapshot()
        // Resolve the journal-owned key before deleting any evidence. For V3 journals
        // without an alias record, use the historical coordinator alias; V2 plaintext
        // snapshots do not authorize deletion of a Keystore key.
        val aliasFile = File(journal, ROLLBACK_KEY_ALIAS_FILE)
        val legacyAliasFile = File(journal, LEGACY_ROLLBACK_KEY_ALIAS_FILE)
        val aliasPresences = listOf(aliasFile, legacyAliasFile).map { pathPresenceNoFollow(it.toPath()) }
        if (aliasPresences.any { it == PathPresence.UNKNOWN }) {
            throw IOException("Не удалось определить alias ключа отката; журнал сохранён.")
        }
        val aliasPresence = if (aliasPresences.any { it == PathPresence.PRESENT }) {
            PathPresence.PRESENT
        } else PathPresence.ABSENT
        val pendingPresence = pathPresenceNoFollow(marker.toPath())
        val pendingMarkerVersion = when (pendingPresence) {
            PathPresence.ABSENT -> null // A prior cleanup pass may already have removed this marker.
            PathPresence.UNKNOWN -> throw IOException("Не удалось определить состояние pending-маркера; журнал сохранён.")
            PathPresence.PRESENT -> {
                if (Files.isSymbolicLink(marker.toPath()) ||
                    !Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)
                ) throw IOException("Pending-маркер небезопасен; rollback-данные сохранены.")
                val maximumMarkerBytes = maxOf(
                    "GLAFIRA_RESTORE_ROLLBACK_V2".toByteArray(Charsets.UTF_8).size,
                    "GLAFIRA_RESTORE_ROLLBACK_V3".toByteArray(Charsets.UTF_8).size
                )
                val version = readBoundedMarker(marker, maximumMarkerBytes)?.trim()
                    ?: throw IOException("Pending-маркер повреждён; rollback-данные сохранены.")
                if (version != "GLAFIRA_RESTORE_ROLLBACK_V2" &&
                    version != "GLAFIRA_RESTORE_ROLLBACK_V3"
                ) throw IOException("Неподдерживаемая версия pending-маркера; rollback-данные сохранены.")
                version
            }
        }
        if (aliasPresence == PathPresence.UNKNOWN) {
            throw IOException("Не удалось определить alias ключа отката; журнал сохранён.")
        }
        val hasV3PendingMarker = pendingMarkerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3"
        if (pendingMarkerVersion == "GLAFIRA_RESTORE_ROLLBACK_V2" &&
            aliasPresence == PathPresence.PRESENT
        ) throw IOException("V2 pending-маркер не может владеть записью V3 alias; журнал сохранён.")
        val journalCipher = when {
            aliasPresence == PathPresence.PRESENT -> rollbackCipherForJournal()
            hasV3PendingMarker -> rollbackCipher
            else -> null
        }
        if (journalCipher != null && journalCipher.keyExists()) {
            val databasePresence = pathPresenceNoFollow(safetyDatabase.toPath())
            if (databasePresence != PathPresence.PRESENT ||
                !Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Нельзя удалить ключ отката без доступного зашифрованного снимка для проверки владения; журнал сохранён.")
            }
            // Authenticate the exact encrypted snapshot with this alias before deleting the
            // key. If cleanup is interrupted after key deletion, the next pass sees the key
            // absent and can safely finish removing the already-authenticated rollback files.
            val verification = File(app.cacheDir, "glafira-rollback-key-proof-${UUID.randomUUID()}.tmp")
            try {
                journalCipher.decrypt(safetyDatabase, verification)
                taskStore.verifyConsistentSnapshot(verification)
            } finally {
                Files.deleteIfExists(verification.toPath())
            }
            journalCipher.deleteKey()
        }
        check(!safetyArchive.exists() || safetyArchive.delete()) {
            "Не удалось удалить архив отката; журнал завершения сохранён."
        }
        check(!safetyDatabase.exists() || safetyDatabase.delete()) {
            "Не удалось удалить снимок отката; журнал завершения сохранён."
        }
        syncDirectory(journal)
        deleteKnownJournalFile(marker)
        deleteKnownJournalFile(File(journal, ROLLBACK_KEY_ALIAS_FILE))
        deleteKnownJournalFile(File(journal, LEGACY_ROLLBACK_KEY_ALIAS_FILE))
        deleteKnownJournalFile(File(journal, PREPARATION_OWNER_MARKER))
        val committedPath = committedMarker.toPath()
        val hasUnexpectedJournalEntries = Files.newDirectoryStream(journal.toPath()).use { entries ->
            entries.any { it.toAbsolutePath().normalize() != committedPath.toAbsolutePath().normalize() }
        }
        if (hasUnexpectedJournalEntries) {
            throw IOException("В журнале восстановления остались неизвестные данные; маркер завершения сохранён.")
        }
        check(Files.deleteIfExists(committedPath)) { "Не удалось удалить маркер завершения восстановления." }
        try {
            syncDirectory(journal)
            // Non-recursive removal refuses to erase an unexpected journal entry. If the
            // parent fsync fails after unlink, restore a durable committed marker for retry.
            check(Files.deleteIfExists(journal.toPath())) { "Не удалось удалить каталог журнала восстановления." }
            syncDirectory(app.noBackupFilesDir)
            clearCleanupPendingMarker()
        } catch (cleanupFailure: Throwable) {
            try {
                republishCommittedMarkerAfterCleanupFailure()
            } catch (republishFailure: Throwable) {
                cleanupFailure.addSuppressed(republishFailure)
            }
            throw cleanupFailure
        }
    }

    /**
     * Durably publish the independent cleanup-pending marker before removing the committed
     * journal. This marker keeps startup recovery gated while journal deletion is in progress.
     */
    private fun ensureCleanupPendingMarker() {
        val markerPath = cleanupPendingMarker.toPath()
        if (Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(markerPath) ||
                !Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS) ||
                !markerMatches(cleanupPendingMarker, CLEANUP_PENDING_VALUE)
            ) throw IOException("Маркер незавершённой очистки небезопасен или повреждён.")
            FileOutputStream(cleanupPendingMarker, true).use { it.fd.sync() }
            syncDirectory(app.noBackupFilesDir)
            return
        }
        if (!Files.notExists(markerPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние маркера незавершённой очистки.")
        }
        val temporary = File(app.noBackupFilesDir, "$CLEANUP_PENDING_MARKER.tmp")
        val temporaryPath = temporary.toPath()
        if (Files.exists(temporaryPath, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(temporaryPath) ||
                !Files.isRegularFile(temporaryPath, LinkOption.NOFOLLOW_LINKS)
            ) throw IOException("Временный маркер незавершённой очистки небезопасен.")
            if (!markerMatches(temporary, CLEANUP_PENDING_VALUE)) {
                check(Files.deleteIfExists(temporaryPath))
                syncDirectory(app.noBackupFilesDir)
            } else {
                FileOutputStream(temporary, true).use { it.fd.sync() }
            }
        }
        if (!Files.exists(temporaryPath, LinkOption.NOFOLLOW_LINKS)) {
            check(temporary.createNewFile())
            FileOutputStream(temporary, false).use { output ->
                output.write(CLEANUP_PENDING_VALUE.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
        }
        check(temporary.renameTo(cleanupPendingMarker)) {
            "Не удалось атомарно опубликовать маркер незавершённой очистки."
        }
        syncDirectory(app.noBackupFilesDir)
    }

    private fun rollbackCipherForJournal(): GlafiraRollbackSnapshotCipher {
        val aliasFiles = listOf(
            File(journal, ROLLBACK_KEY_ALIAS_FILE),
            File(journal, LEGACY_ROLLBACK_KEY_ALIAS_FILE)
        )
        val presences = aliasFiles.map { pathPresenceNoFollow(it.toPath()) }
        if (presences.any { it == PathPresence.UNKNOWN }) {
            throw IOException("Не удалось определить alias ключа отката; Core заблокирован.")
        }
        val aliases = aliasFiles.zip(presences)
            .filter { (_, presence) -> presence == PathPresence.PRESENT }
            .map { (file, _) ->
                if (Files.isSymbolicLink(file.toPath()) ||
                    !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                ) throw IOException("Запись alias ключа отката небезопасна.")
                readBoundedMarker(file, 180)?.trim()
                    ?: throw IOException("Запись alias ключа отката повреждена.")
            }
        if (aliases.distinct().size > 1) {
            throw IOException("Записи alias ключа отката противоречат друг другу; Core заблокирован.")
        }
        val alias = aliases.firstOrNull() ?: return rollbackCipher
        val allowedAlias = alias == GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS ||
            alias.matches(Regex("glafira_test_rollback_[a-f0-9]{32}(?:_(?:second|third))?")) ||
            alias.matches(Regex("glafira_test_portable_rollback_[a-f0-9]{32}"))
        if (!allowedAlias) {
            throw IOException("Запись alias ключа отката не принадлежит разрешённому пространству GLAFIRA.")
        }
        return GlafiraRollbackSnapshotCipher(alias)
    }

    private fun deleteKnownJournalFile(file: File) {
        when (pathPresenceNoFollow(file.toPath())) {
            PathPresence.ABSENT -> return
            PathPresence.UNKNOWN -> throw IOException("Не удалось проверить файл журнала: ${file.name}")
            PathPresence.PRESENT -> Unit
        }
        if (Files.isSymbolicLink(file.toPath()) ||
            !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) throw IOException("Файл журнала небезопасен: ${file.name}")
        check(Files.deleteIfExists(file.toPath())) { "Не удалось удалить файл журнала: ${file.name}" }
        syncDirectory(journal)
    }

    private fun clearCleanupPendingMarker() {
        val path = cleanupPendingMarker.toPath()
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось подтвердить отсутствие маркера незавершённой очистки.")
        }
        if (Files.isSymbolicLink(path) ||
            !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) ||
            !markerMatches(cleanupPendingMarker, CLEANUP_PENDING_VALUE)
        ) throw IOException("Нельзя безопасно удалить маркер незавершённой очистки.")
        // Reconfirm the journal deletion before removing its only remaining recovery signal.
        syncDirectory(app.noBackupFilesDir)
        check(Files.deleteIfExists(path))
        try {
            runtimeHooks.afterCleanupPendingMarkerUnlinked()
            syncDirectory(app.noBackupFilesDir)
        } catch (syncFailure: Throwable) {
            // If the post-unlink directory barrier fails, restore the gate-visible marker.
            try {
                ensureCleanupPendingMarker()
            } catch (republishFailure: Throwable) {
                syncFailure.addSuppressed(republishFailure)
            }
            throw syncFailure
        }
    }

    private fun republishCommittedMarkerAfterCleanupFailure() {
        val journalPath = journal.toPath()
        if (Files.notExists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(journalPath)
            // Publish the durable commit marker before the parent-directory fsync.
            // If the parent barrier fails, recovery must still see the marker.
        } else if (!Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние каталога журнала; committed-маркер не восстановлен.")
        }
        if (Files.isSymbolicLink(journalPath) || !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог журнала заменён ссылкой или файлом; committed-маркер не восстановлен.")
        }
        val markerPath = committedMarker.toPath()
        if (Files.exists(markerPath, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(markerPath) || !Files.isRegularFile(markerPath, LinkOption.NOFOLLOW_LINKS) ||
                !markerMatches(committedMarker, COMMITTED_VALUE)
            ) throw IOException("Невозможно подтвердить повторно опубликованный committed-маркер.")
        } else {
            if (!Files.notExists(markerPath, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Не удалось определить состояние committed-маркера.")
            }
            val temporary = File(journal, "$COMMITTED_MARKER.republish.tmp")
            val temporaryPath = temporary.toPath()
            if (Files.exists(temporaryPath, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(temporaryPath) ||
                    !Files.isRegularFile(temporaryPath, LinkOption.NOFOLLOW_LINKS)
                ) throw IOException("Временный маркер повторной публикации небезопасен.")
                if (!markerMatches(temporary, COMMITTED_VALUE)) {
                    check(Files.deleteIfExists(temporaryPath)) {
                        "Не удалось удалить неполный временный маркер повторной публикации."
                    }
                    syncDirectory(journal)
                } else {
                    FileOutputStream(temporary, true).use { it.fd.sync() }
                }
            }
            if (!Files.exists(temporaryPath, LinkOption.NOFOLLOW_LINKS)) {
                check(temporary.createNewFile()) { "Не удалось создать временный маркер повторной публикации." }
                FileOutputStream(temporary, false).use { output ->
                    output.write(COMMITTED_VALUE.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            }
            check(temporary.renameTo(committedMarker)) {
                "Не удалось атомарно восстановить committed-маркер."
            }
        }
        syncDirectory(journal)
        syncDirectory(app.noBackupFilesDir)
    }

    /** Remove only the known plaintext portable export; preserve unexpected staging data. */
    private fun deleteCommittedPortableSnapshot(rejectUnexpectedEntries: Boolean = false) {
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
            // Remove the known plaintext file before inspecting unrelated entries. An
            // unexpected file must never keep decrypted task/result data on disk.
            if (exportExists) Files.delete(export)
            // Re-confirm the directory barrier on every retry, including when the known
            // export is already absent after a previous unlink/fsync failure.
            syncDirectory(directory.toFile())
            var unexpectedEntry = false
            Files.newDirectoryStream(directory).use { entries ->
                for (entry in entries) {
                    if (entry.toAbsolutePath().normalize() != export) unexpectedEntry = true
                }
            }
            if (unexpectedEntry) {
                // Restore cleanup preserves unrelated owner data. Backup creation, however,
                // must not report success while unexpected staging data blocks the next backup.
                if (rejectUnexpectedEntries) {
                    throw IOException("В каталоге резервного снимка остались посторонние данные; создание архива отменено.")
                }
                return
            }
            Files.delete(directory)
            syncDirectory(app.filesDir)
        } else {
            syncDirectory(app.filesDir)
        }
    }

    /** Sync only archive-mutated files and the restored preferences file, without following links. */
    private fun syncRestoredFiles(changedPaths: Set<File>) {
        val roots = listOf(app.filesDir, File(app.applicationInfo.dataDir, "shared_prefs"))
            .map { it.toPath().toAbsolutePath().normalize() }
        val directories = linkedSetOf<Path>()
        changedPaths.forEach { changed ->
            val target = changed.toPath().toAbsolutePath().normalize()
            val root = roots.firstOrNull { target.startsWith(it) }
                ?: throw IOException("Restore attempted to sync a path outside the app data roots.")
            var current = root
            if (Files.isSymbolicLink(current)) throw IOException("Restore data root is a symbolic link.")
            for (part in root.relativize(target)) {
                current = current.resolve(part)
                when (pathPresenceNoFollow(current)) {
                    PathPresence.PRESENT -> if (Files.isSymbolicLink(current)) {
                        throw IOException("Restore path contains a symbolic link; Core remains blocked.")
                    }
                    PathPresence.ABSENT -> break
                    PathPresence.UNKNOWN -> throw IOException("Could not inspect a restored path component.")
                }
            }
            when (pathPresenceNoFollow(target)) {
                PathPresence.PRESENT -> {
                    if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                        sync(target.toFile())
                    } else if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("Restored path is neither a regular file nor a directory.")
                    }
                }
                PathPresence.ABSENT -> Unit // a deleted archive path is made durable by its parent fsync
                PathPresence.UNKNOWN -> throw IOException("Could not inspect a restored file before fsync.")
            }
            var parent = target.parent
            while (parent != null && parent.startsWith(root)) {
                directories.add(parent)
                if (parent == root) break
                parent = parent.parent
            }
        }
        directories.sortedByDescending { it.nameCount }.forEach { directory ->
            when (pathPresenceNoFollow(directory)) {
                PathPresence.PRESENT -> {
                    if (Files.isSymbolicLink(directory) ||
                        !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    ) throw IOException("A restored parent directory is unsafe.")
                    syncDirectory(directory.toFile())
                }
                PathPresence.ABSENT -> Unit
                PathPresence.UNKNOWN -> throw IOException("Could not inspect a restored parent directory.")
            }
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
        private const val CLEANUP_PENDING_MARKER = ".glafira-restore-cleanup.pending"
        private const val CLEANUP_PENDING_VALUE = "GLAFIRA_RESTORE_CLEANUP_PENDING_V1"
        private const val ROLLBACK_KEY_ALIAS_FILE = "rollback-key.alias"
        private const val LEGACY_ROLLBACK_KEY_ALIAS_FILE = "rollback-key-alias"
        private const val PREPARATION_OWNER_MARKER = ".preparation-owner"
        private const val PREPARATION_OWNER_TEMP_MARKER = ".preparation-owner.tmp"
        private const val PREPARATION_OWNER_VALUE = "GLAFIRA_RESTORE_JOURNAL_PREPARATION_V1"
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        private enum class PathPresence { PRESENT, ABSENT, UNKNOWN }

        private fun pathPresenceNoFollow(path: Path): PathPresence = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            PathPresence.PRESENT
        } catch (_: NoSuchFileException) {
            PathPresence.ABSENT
        } catch (_: Exception) {
            PathPresence.UNKNOWN
        }

        fun hasInterruptedRestore(context: Context): Boolean {
            val app = context.applicationContext
            val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
            if (pathPresenceNoFollow(journal.toPath()) != PathPresence.ABSENT) return true
            val marker = File(journal, JOURNAL_MARKER)
            val committed = File(journal, COMMITTED_MARKER)
            val cleanupPending = File(app.noBackupFilesDir, CLEANUP_PENDING_MARKER)
            if (pathPresenceNoFollow(marker.toPath()) != PathPresence.ABSENT ||
                pathPresenceNoFollow(committed.toPath()) != PathPresence.ABSENT ||
                pathPresenceNoFollow(cleanupPending.toPath()) != PathPresence.ABSENT
            ) return true
            val stale = app.cacheDir.listFiles { file ->
                file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
            } ?: return true
            return stale.any { pathPresenceNoFollow(it.toPath()) != PathPresence.ABSENT && !it.delete() }
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
