package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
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

/**
 * Runtime boundary used by backup maintenance. Production pauses pending delivery and Core;
 * only tests with explicit fixture-local hooks bypass those side effects.
 */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun beforeCommittedJournalCleanup()
    fun beforeRollbackPreparation() = Unit
    fun beforeCommittedJournalDirectoryDelete() = Unit
    fun beforeCommittedMarkerRepublishRename() = Unit
    fun beforeSelectedArchiveCleanup(selectedArchive: File) = Unit
    fun beforeRestoredPreferencesFileSync(file: File) = Unit
    fun beforeDirectorySync(directory: File) = Unit
    fun afterDirectorySync(directory: File) = Unit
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
    private val markerlessCleanupMarker get() = File(app.noBackupFilesDir, MARKERLESS_CLEANUP_MARKER)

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
                var committedThisAttempt = false
                var completedRestoreVerification: BackupVerification? = null
                var recoveryCleanedSnapshot = false
                var primaryRestoreFailure: Throwable? = null
                val selected = File(app.cacheDir, "glafira-selected-${UUID.randomUUID()}.glb")
                try {
                    // Preflight is inside the protected try/finally: even a failed recovery
                    // must still attempt plaintext-export and selected-archive cleanup.
                    recoverInterruptedRestore(
                        passphrase,
                        onSnapshotCleaned = { recoveryCleanedSnapshot = true }
                    )
                    // Preflight cleanup belongs to the previous restore generation. A new
                    // restore must establish its own snapshot-removal durability barrier.
                    recoveryCleanedSnapshot = false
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
                        val verification = BackupArchive.restore(app, selected, passphrase)
                        completedVerification = verification
                        completedRestoreVerification = verification
                        syncRestoredFiles()
                        portable.restore(snapshot)
                        recoverPendingAfterRestore(app)
                        if (BackupArchive.hasRestoreReplacementTemps(app)) {
                            throw IOException("Восстановление оставило зарегистрированные временные файлы; Core остаётся заблокирован до очистки.")
                        }
                        runtimeHooks.pauseForRestore(app)
                        checkpointDatabase()
                        clearJournal(
                            onCommitted = { committedThisAttempt = true },
                            onSnapshotCleaned = { recoveryCleanedSnapshot = true }
                        )
                        verification
                    } catch (error: Throwable) {
                        val commitMarkerProbe = runCatching {
                            pathExistsNoFollow(committedMarker.toPath())
                        }
                        commitMarkerProbe.exceptionOrNull()?.let(error::addSuppressed)
                        var recoveryConfirmedCommit = false
                        val cleanupSucceeded = try {
                            recoverInterruptedRestore(
                                passphrase,
                                onCommitted = { recoveryConfirmedCommit = true },
                                onSnapshotCleaned = { recoveryCleanedSnapshot = true },
                                snapshotAlreadyDurable = recoveryCleanedSnapshot
                            )
                            !pathExistsNoFollow(journal.toPath())
                        } catch (rollback: Throwable) {
                            error.addSuppressed(rollback)
                            false
                        }
                        if (!recoveryCleanedSnapshot) {
                            try {
                                deleteCommittedPortableSnapshot {
                                    recoveryCleanedSnapshot = true
                                }
                            } catch (cleanup: Throwable) {
                                error.addSuppressed(cleanup)
                            }
                        }
                        val restoreWasCommitted = committedThisAttempt || recoveryConfirmedCommit
                        if (restoreWasCommitted && !cleanupSucceeded) {
                            committedThisAttempt = true
                            throw CommittedRestoreCleanupPendingException(
                                completedVerification ?: throw error,
                                error
                            )
                        }
                        if (restoreWasCommitted) {
                            committedThisAttempt = true
                            completedVerification ?: throw error
                        } else {
                            throw error
                        }
                    }
                } catch (error: Throwable) {
                    primaryRestoreFailure = error
                    throw error
                } finally {
                    var selectedArchiveCleanupFailure: Throwable? = null
                    var portableSnapshotCleanupFailure: Throwable? = null
                    try {
                        runtimeHooks.beforeSelectedArchiveCleanup(selected)
                        if (pathExistsNoFollow(selected.toPath())) {
                            check(selected.delete()) { "Не удалось удалить временную копию выбранного архива." }
                        }
                    } catch (cleanup: Throwable) {
                        selectedArchiveCleanupFailure = cleanup
                    }
                    val snapshotDirectory = File(app.filesDir, ".glafira-core-snapshot").toPath()
                    var snapshotProbeFailure: Throwable? = null
                    val snapshotNeedsCleanup = try {
                        !recoveryCleanedSnapshot || pathExistsNoFollow(snapshotDirectory)
                    } catch (probeFailure: Throwable) {
                        snapshotProbeFailure = probeFailure
                        true
                    }
                    if (snapshotNeedsCleanup) {
                        try {
                            cleanupPortableSnapshotPreservingUnexpected()
                            // A successful guarded cleanup re-establishes the durable state;
                            // an earlier status-probe failure no longer determines the outcome.
                            snapshotProbeFailure = null
                        } catch (cleanup: Throwable) {
                            snapshotProbeFailure?.let(cleanup::addSuppressed)
                            portableSnapshotCleanupFailure = cleanup
                        }
                    }
                    snapshotProbeFailure?.let { probeFailure ->
                        if (portableSnapshotCleanupFailure == null) portableSnapshotCleanupFailure = probeFailure
                        else portableSnapshotCleanupFailure!!.addSuppressed(probeFailure)
                    }
                    val primary = primaryRestoreFailure
                    if (primary != null) {
                        selectedArchiveCleanupFailure?.let { addSuppressedIfNotReachable(primary, it) }
                        portableSnapshotCleanupFailure?.let { addSuppressedIfNotReachable(primary, it) }
                    }
                    if (committedThisAttempt) {
                        val verification = completedRestoreVerification ?: throw (
                            primary ?: portableSnapshotCleanupFailure ?: selectedArchiveCleanupFailure
                                ?: IllegalStateException("Committed restore verification is unavailable.")
                        )
                        val pendingStateProbe = runCatching {
                            GlafiraCoreBackupCoordinator.hasInterruptedRestore(app)
                        }
                        val recoveryStillPending = primary is CommittedRestoreCleanupPendingException ||
                            pendingStateProbe.getOrDefault(true)
                        pendingStateProbe.exceptionOrNull()?.let { probeFailure ->
                            primary?.addSuppressed(probeFailure)
                            if (portableSnapshotCleanupFailure == null) portableSnapshotCleanupFailure = probeFailure
                            else portableSnapshotCleanupFailure!!.addSuppressed(probeFailure)
                        }
                        if (recoveryStillPending && (portableSnapshotCleanupFailure != null || selectedArchiveCleanupFailure != null)) {
                            val pending = primary as? CommittedRestoreCleanupPendingException
                                ?: CommittedRestoreCleanupPendingException(
                                    verification, portableSnapshotCleanupFailure ?: checkNotNull(selectedArchiveCleanupFailure)
                                )
                            portableSnapshotCleanupFailure?.let { addSuppressedIfNotReachable(pending, it) }
                            selectedArchiveCleanupFailure?.let { addSuppressedIfNotReachable(pending, it) }
                            if (selectedArchiveCleanupFailure != null) {
                                pending.leftoverArchivePath = selected.absolutePath
                            }
                            throw pending
                        }
                        if (portableSnapshotCleanupFailure != null) {
                            val pending = CommittedRestoreCleanupPendingException(
                                verification,
                                primary ?: portableSnapshotCleanupFailure
                            )
                            if (selectedArchiveCleanupFailure != null) {
                                pending.leftoverArchivePath = selected.absolutePath
                                addSuppressedIfNotReachable(pending, selectedArchiveCleanupFailure)
                            }
                            throw pending
                        }
                        if (selectedArchiveCleanupFailure != null) {
                            throw CommittedRestoreArchiveCleanupException(
                                verification,
                                selected.absolutePath,
                                primary ?: selectedArchiveCleanupFailure
                            )
                        }
                    } else if (primary == null) {
                        val first = selectedArchiveCleanupFailure ?: portableSnapshotCleanupFailure
                        if (first != null) {
                            val second = if (first === selectedArchiveCleanupFailure)
                                portableSnapshotCleanupFailure else selectedArchiveCleanupFailure
                            second?.let(first::addSuppressed)
                            throw first
                        }
                    }
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val directory = File(app.filesDir, ".glafira-core-snapshot")
        if (pathExistsNoFollow(directory.toPath())) {
            cleanupPortableSnapshotPreservingUnexpected()
            if (pathExistsNoFollow(directory.toPath())) {
                throw IOException("Каталог переносимого снимка содержит данные, не принадлежащие текущему экспорту.")
            }
        }
        check(directory.mkdirs())
        var createdArchive: File? = null
        var primaryFailure: Throwable? = null
        try {
            portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
            val archive = BackupArchive.create(app, passphrase)
            createdArchive = archive
            return archive
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            try {
                cleanupPortableSnapshotPreservingUnexpected()
            } catch (cleanup: Throwable) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(cleanup)
                } else {
                    val archive = createdArchive
                    if (archive != null) {
                        val archiveRemovalFailure = runCatching {
                            if (pathExistsNoFollow(archive.toPath())) {
                                check(archive.delete()) { "Не удалось удалить временный архив ${archive.absolutePath}." }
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
    }

    internal fun prepareRollback(passphrase: CharArray) {
        runtimeHooks.beforeRollbackPreparation()
        check(!pathExistsNoFollow(journal.toPath())) {
            "Каталог предыдущего восстановления существует; сначала завершите его безопасную очистку."
        }
        check(journal.mkdirs())
        try {
            // Publish the exact key owner before creating a Keystore key or encrypted snapshot.
            // A crash can then never leave a newly-created key without its ownership metadata.
            writeRollbackKeyAlias(journal)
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
        } catch (error: Throwable) {
            // Keep the exact pre-marker artifacts for markerless recovery. Recursive deletion
            // here could erase an alias marker or evidence needed to reclaim only this journal's key.
            if (!pathExistsNoFollow(marker.toPath()) &&
                pathExistsNoFollow(safetyDatabase.toPath()) &&
                !pathExistsNoFollow(rollbackKeyAliasMarker.toPath())
            ) {
                try {
                    writeRollbackKeyAlias(journal)
                } catch (markerFailure: Throwable) {
                    error.addSuppressed(markerFailure)
                }
            }
            throw error
        }
    }

    private fun writeRollbackKeyAlias(directory: File) {
        val temporary = File(directory, "rollback-key-alias.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(rollbackCipher.keyAlias.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        check(temporary.renameTo(rollbackKeyAliasMarker)) {
            "Не удалось сохранить идентификатор ключа отката."
        }
        syncDirectory(directory)
    }

    private fun rollbackCipherForJournal(): GlafiraRollbackSnapshotCipher {
        if (!pathExistsNoFollow(rollbackKeyAliasMarker.toPath())) {
            // Legacy V3 journals used the stable installation alias. V2 never owns a key.
            return GlafiraRollbackSnapshotCipher(GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS)
        }
        if (Files.isSymbolicLink(rollbackKeyAliasMarker.toPath()) ||
            !Files.isRegularFile(rollbackKeyAliasMarker.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("Идентификатор ключа отката небезопасен; журнал сохранён.")
        }
        val alias = readBoundedMarker(rollbackKeyAliasMarker, 180)
            ?: throw IOException("Идентификатор ключа отката слишком велик; журнал сохранён.")
        if (alias.isBlank() || alias.length > 180 ||
            !alias.matches(Regex("[A-Za-z0-9_.-]{1,180}"))
        ) {
            throw IOException("Идентификатор ключа отката повреждён; журнал сохранён.")
        }
        return GlafiraRollbackSnapshotCipher(alias)
    }

    private fun cleanupStaleDecryptedRollbackSnapshots() {
        val stale = app.cacheDir.listFiles { file ->
            (file.name.startsWith("glafira-rollback-recovery-") ||
                file.name.startsWith("glafira-committed-rollback-verify-") ||
                file.name.startsWith("glafira-uncommitted-rollback-verify-")) && file.name.endsWith(".tmp")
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

    private fun validateMarkerlessCleanupMarker(path: Path = markerlessCleanupMarker.toPath()) {
        if (!pathExistsNoFollow(path)) return
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Маркер завершения очистки журнала небезопасен; Core остаётся заблокирован.")
        }
        val markerFile = path.toFile()
        if (!markerMatches(markerFile, MARKERLESS_CLEANUP_VALUE)) {
            throw IOException("Маркер завершения очистки журнала повреждён; Core остаётся заблокирован.")
        }
    }

    /** Publish the independent retry marker atomically before deleting the empty journal. */
    private fun ensureMarkerlessCleanupMarker() {
        val path = markerlessCleanupMarker.toPath()
        validateMarkerlessCleanupMarker(path)
        if (pathExistsNoFollow(path)) return

        val temporary = File(app.noBackupFilesDir, "$MARKERLESS_CLEANUP_MARKER.tmp").toPath()
        if (pathExistsNoFollow(temporary)) {
            if (Files.isSymbolicLink(temporary) ||
                !Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Временный маркер завершения очистки небезопасен; Core остаётся заблокирован.")
            }
            if (!markerMatches(temporary.toFile(), MARKERLESS_CLEANUP_VALUE)) {
                // A crash may leave a truncated, unpublished temp file. It is not
                // authoritative; replace only this regular no-follow temp, never a link.
                if (!Files.deleteIfExists(temporary)) {
                    throw IOException("Не удалось удалить незавершённый временный маркер очистки.")
                }
                syncDirectory(app.noBackupFilesDir)
            }
        }
        if (!pathExistsNoFollow(temporary)) {
            FileChannel.open(
                temporary,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            ).use { channel ->
                val buffer = ByteBuffer.wrap(MARKERLESS_CLEANUP_VALUE.toByteArray(Charsets.UTF_8))
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
        }
        try {
            Files.move(temporary, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (alreadyPublished: java.nio.file.FileAlreadyExistsException) {
            validateMarkerlessCleanupMarker(path)
            Files.deleteIfExists(temporary)
        }
        syncDirectory(app.noBackupFilesDir)
        validateMarkerlessCleanupMarker(path)
    }

    /** Keep an independent retry marker until the parent sync confirms journal deletion. */
    private fun removeMarkerlessJournal() {
        ensureMarkerlessCleanupMarker()
        if (!Files.deleteIfExists(journal.toPath())) {
            throw IOException("Не удалось удалить пустой журнал незавершённой подготовки отката.")
        }
        syncDirectory(app.noBackupFilesDir)
        completeMarkerlessJournalRemoval()
    }

    /** Retry the parent barrier and clear the independent indicator only after it succeeds. */
    private fun completeMarkerlessJournalRemoval() {
        val path = markerlessCleanupMarker.toPath()
        val temporary = File(app.noBackupFilesDir, "$MARKERLESS_CLEANUP_MARKER.tmp").toPath()
        validateMarkerlessCleanupMarker(path)
        if (pathExistsNoFollow(temporary)) {
            if (Files.isSymbolicLink(temporary) ||
                !Files.isRegularFile(temporary, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Временный маркер завершения очистки небезопасен; Core остаётся заблокирован.")
            }
            // The published marker is the authoritative recovery evidence. This
            // duplicate temp may be truncated by a crash, so remove it only after
            // proving it is a regular no-follow file.
            if (!Files.deleteIfExists(temporary)) {
                throw IOException("Не удалось удалить временный маркер завершения очистки.")
            }
            syncDirectory(app.noBackupFilesDir)
        }
        if (!pathExistsNoFollow(path)) return
        syncDirectory(app.noBackupFilesDir)
        if (!Files.deleteIfExists(path)) {
            throw IOException("Не удалось удалить маркер завершения очистки журнала.")
        }
        syncDirectory(app.noBackupFilesDir)
    }

    private fun recoverInterruptedRestore(
        passphrase: CharArray,
        onCommitted: () -> Unit = {},
        onSnapshotCleaned: () -> Unit = {},
        snapshotAlreadyDurable: Boolean = false
    ) {
        if (pathExistsNoFollow(journal.toPath()) && Files.isSymbolicLink(journal.toPath())) {
            throw IOException("Обнаружена символическая ссылка вместо журнала восстановления; чтение и очистка остановлены.")
        }
        if (pathExistsNoFollow(marker.toPath()) &&
            (Files.isSymbolicLink(marker.toPath()) ||
                !Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS))
        ) {
            throw IOException("Маркер начала восстановления не является обычным файлом; откатные данные сохранены.")
        }
        if (pathExistsNoFollow(committedMarker.toPath()) &&
            (Files.isSymbolicLink(committedMarker.toPath()) ||
                !Files.isRegularFile(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS))
        ) {
            throw IOException("Маркер завершения восстановления не является обычным файлом; откатные данные сохранены.")
        }
        // Validate the independent cleanup evidence before deleting any recovery
        // artifacts or key metadata. A leftover temp is also validated and atomically
        // promoted so an interrupted marker publication cannot be mistaken for absence.
        validateMarkerlessCleanupMarker()
        val markerlessTemporary = File(
            app.noBackupFilesDir,
            "$MARKERLESS_CLEANUP_MARKER.tmp"
        ).toPath()
        if (pathExistsNoFollow(markerlessTemporary) &&
            !pathExistsNoFollow(markerlessCleanupMarker.toPath())
        ) {
            // The temp is not authoritative until promoted. Let the publisher repair
            // a crash-truncated regular temp; it still rejects symlinks and special files.
            ensureMarkerlessCleanupMarker()
        }
        cleanupStaleDecryptedRollbackSnapshots()
        BackupArchive.cleanupRestoreReplacementTemps(app)
        if (!pathExistsNoFollow(journal.toPath()) && pathExistsNoFollow(markerlessCleanupMarker.toPath())) {
            completeMarkerlessJournalRemoval()
        }
        if (pathExistsNoFollow(committedMarker.toPath())) {
            // Validate the exact marker before telling callers that restored data is committed.
            validateCommittedMarker()
            // Re-sync this exact journal before deleting rollback evidence, including
            // when recovery runs through a newly constructed coordinator.
            syncDirectory(journal)
            onCommitted()
            cleanupCommittedJournal(
                onSnapshotCleaned = onSnapshotCleaned,
                snapshotAlreadyDurable = snapshotAlreadyDurable
            )
            return
        }
        if (!pathExistsNoFollow(marker.toPath())) {
            if (pathExistsNoFollow(journal.toPath())) {
                val republishTemporary = File(journal, "${COMMITTED_MARKER}.republish.tmp")
                if (pathExistsNoFollow(republishTemporary.toPath())) {
                    if (Files.isSymbolicLink(republishTemporary.toPath()) ||
                        !Files.isRegularFile(republishTemporary.toPath(), LinkOption.NOFOLLOW_LINKS)
                    ) throw IOException("Временный committed-маркер небезопасен; Core остаётся заблокирован.")
                    val temporaryIsCommitted = markerMatches(republishTemporary, COMMITTED_VALUE)
                    val otherEntries = Files.newDirectoryStream(journal.toPath()).use { entries ->
                        entries.map { it.fileName.toString() }
                            .filter { it != republishTemporary.name }.toList()
                    }
                    val unexpectedEntries = otherEntries.filter { it != rollbackKeyAliasMarker.name }
                    if (unexpectedEntries.isNotEmpty()) {
                        throw IOException("После сбоя republication в журнале остались дополнительные данные; Core заблокирован.")
                    }
                    if (rollbackKeyAliasMarker.exists() || Files.isSymbolicLink(rollbackKeyAliasMarker.toPath())) {
                        if (Files.isSymbolicLink(rollbackKeyAliasMarker.toPath()) ||
                            !Files.isRegularFile(rollbackKeyAliasMarker.toPath(), LinkOption.NOFOLLOW_LINKS)
                        ) throw IOException("Остаточный идентификатор ключа отката небезопасен; Core заблокирован.")
                        // The key was authenticated/deleted before the pending marker was removed.
                        // This is metadata-only cleanup; never use it to select a Keystore key.
                        check(Files.deleteIfExists(rollbackKeyAliasMarker.toPath()))
                        syncDirectory(journal)
                    }
                    if (temporaryIsCommitted) {
                        // A directory fsync cannot make previously buffered marker contents durable.
                        // Force the validated file itself before publishing its final name.
                        FileChannel.open(
                            republishTemporary.toPath(),
                            StandardOpenOption.WRITE
                        ).use { channel -> channel.force(true) }
                        check(republishTemporary.renameTo(committedMarker)) { "Не удалось восстановить committed-маркер из временного файла." }
                        syncDirectory(journal)
                        validateCommittedMarker()
                        onCommitted()
                        cleanupCommittedJournal(onSnapshotCleaned, snapshotAlreadyDurable)
                        return
                    }
                    // The temp name is created only after rollback evidence and the pending marker
                    // have been removed. A partial regular temp therefore represents committed cleanup.
                    check(Files.deleteIfExists(republishTemporary.toPath()))
                    syncDirectory(journal)
                    check(Files.deleteIfExists(journal.toPath()))
                    syncDirectory(app.noBackupFilesDir)
                    onCommitted()
                    cleanupPortableSnapshotPreservingUnexpected(onSnapshotCleaned)
                    if (pathExistsNoFollow(File(app.filesDir, ".glafira-core-snapshot").toPath())) {
                        throw IOException("После committed cleanup остались данные снимка Core; Core заблокирован.")
                    }
                    return
                }
                val expectedPreparationArtifacts = setOf(
                    safetyDatabase.name,
                    safetyArchive.name,
                    "${JOURNAL_MARKER}.tmp",
                    rollbackKeyAliasMarker.name,
                    "rollback-key-alias.tmp"
                )
                val entries = Files.newDirectoryStream(journal.toPath()).use { stream ->
                    stream.map { it.fileName.toString() }.toList()
                }
                val unexpected = entries.filterNot { it in expectedPreparationArtifacts }
                if (unexpected.isNotEmpty()) {
                    throw IOException(
                        "В журнале восстановления обнаружены неизвестные данные без маркера; " +
                            "Core остаётся заблокирован для проверки: ${unexpected.joinToString()}."
                    )
                }
                entries.forEach { name ->
                    val artifact = File(journal, name)
                    if (Files.isSymbolicLink(artifact.toPath()) ||
                        !Files.isRegularFile(artifact.toPath(), LinkOption.NOFOLLOW_LINKS)
                    ) {
                        throw IOException("Небезопасный артефакт незавершённой подготовки отката: $name")
                    }
                }
                // Authenticate key ownership before unlinking the encrypted database. If
                // verification or key deletion fails, all journal evidence remains available.
                val aliasMarker = File(journal, "rollback-key-alias")
                val aliasTemporary = File(journal, "rollback-key-alias.tmp")
                if (pathExistsNoFollow(aliasTemporary.toPath())) {
                    throw IOException("Временный идентификатор ключа отката не опубликован; журнал сохранён для проверки.")
                }
                if (pathExistsNoFollow(aliasMarker.toPath())) {
                    val writerCipher = rollbackCipherForJournal()
                    if (writerCipher.keyExists()) {
                        if (!Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                            throw IOException("Снимок отката отсутствует; ключ и журнал сохранены для проверки.")
                        }
                        val verify = File(app.cacheDir, "glafira-uncommitted-rollback-verify-${UUID.randomUUID()}.tmp")
                        var verificationFailure: Throwable? = null
                        try {
                            writerCipher.decrypt(safetyDatabase, verify)
                            taskStore.verifyConsistentSnapshot(verify)
                        } catch (error: Throwable) {
                            verificationFailure = error
                        } finally {
                            try {
                                if (pathExistsNoFollow(verify.toPath())) check(verify.delete())
                            } catch (cleanup: Throwable) {
                                if (verificationFailure != null) verificationFailure.addSuppressed(cleanup)
                                else verificationFailure = cleanup
                            }
                        }
                        verificationFailure?.let {
                            throw IOException("Снимок не подтвердил владение ключом отката; журнал сохранён.", it)
                        }
                        writerCipher.deleteKey()
                    }
                }
                // No pending marker means live files were never replaced. Remove only the
                // exact artifacts that prepareRollback() is allowed to publish before its marker.
                entries.forEach { name ->
                    if (!Files.deleteIfExists(File(journal, name).toPath())) {
                        throw IOException("Не удалось удалить незавершённый артефакт отката: $name")
                    }
                }
                removeMarkerlessJournal()
            }
            // Retry the parent-directory durability barrier even when the journal is already absent.
            syncDirectory(app.noBackupFilesDir)
            var snapshotCleaned = false
            cleanupPortableSnapshotPreservingUnexpected {
                snapshotCleaned = true
                onSnapshotCleaned()
            }
            if (pathExistsNoFollow(File(app.filesDir, ".glafira-core-snapshot").toPath())) {
                throw IOException("В каталоге переносимого снимка Core остались данные; Core остаётся заблокирован для проверки.")
            }
            return
        }
        require(
            Files.isRegularFile(safetyArchive.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) { "Повреждён журнал восстановления; Core заблокирован." }
        val markerVersion = readBoundedMarker(
            marker,
            maxOf("GLAFIRA_RESTORE_ROLLBACK_V2".length, "GLAFIRA_RESTORE_ROLLBACK_V3".length)
        )?.trim() ?: throw IOException("Маркер восстановления слишком велик или не читается; Core заблокирован.")
        val encryptedRollback = markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3"
        require(encryptedRollback || markerVersion == "GLAFIRA_RESTORE_ROLLBACK_V2") {
            "Неподдерживаемая версия журнала восстановления; Core заблокирован."
        }
        val decryptedDatabase = if (encryptedRollback) {
            File(app.cacheDir, "glafira-rollback-recovery-${UUID.randomUUID()}.tmp")
        } else null
        val rollbackDatabase = decryptedDatabase ?: safetyDatabase
        try {
            // Unlink only the known plaintext export before applying the safety archive.
            // Defer its directory-fsync barrier until after the database snapshot is restored:
            // a failed fsync must not interrupt rollback after files were restored but before
            // the original Core database was put back. Unknown siblings still block the archive.
            removeKnownPortableSnapshotExportBeforeRollback()
            // Decrypt and validate the database before applying the safety archive to live files.
            // A missing Keystore key must fail closed without regenerating a key or partially restoring files.
            if (encryptedRollback) rollbackCipherForJournal().decrypt(safetyDatabase, rollbackDatabase)
            taskStore.verifyConsistentSnapshot(rollbackDatabase)
            BackupArchive.verify(app, safetyArchive, passphrase)
            BackupArchive.restore(app, safetyArchive, passphrase)
            // The rollback archive's files must be durable before SQLite is checkpointed
            // and the committed marker makes this recovery irreversible.
            syncRestoredFiles()
            taskStore.restoreConsistentSnapshot(rollbackDatabase)
            // Complete the plaintext snapshot's durability barrier only after the original
            // Core database is back. If this fsync fails, keep the journal for owner retry.
            cleanupPortableSnapshotPreservingUnexpected(onSnapshotCleaned)
            runtimeHooks.pauseForRestore(app)
            checkpointDatabase()
            clearJournal(onSnapshotCleaned = onSnapshotCleaned)
            return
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
    private fun clearJournal(
        onCommitted: () -> Unit = {},
        onSnapshotCleaned: () -> Unit = {}
    ) {
        publishCommittedMarker(onCommitted)
        cleanupCommittedJournal(onSnapshotCleaned)
    }

    private fun publishCommittedMarker(onCommitted: () -> Unit = {}) {
        if (pathExistsNoFollow(committedMarker.toPath())) {
            validateCommittedMarker()
            syncDirectory(journal)
            onCommitted()
            return
        }
        validatePendingMarker()
        val temporary = File(journal, "$COMMITTED_MARKER.tmp")
        if (pathExistsNoFollow(temporary.toPath())) {
            if (Files.isSymbolicLink(temporary.toPath()) ||
                !Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Временный committed-маркер небезопасен; откатные данные сохранены.")
            }
            if (markerMatches(temporary, COMMITTED_VALUE)) {
                // Matching bytes are not durable merely because the file can be read.
                // Force the reused temporary marker before publishing it and deleting rollback data.
                FileChannel.open(
                    temporary.toPath(),
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS
                ).use { channel -> channel.force(true) }
                check(temporary.renameTo(committedMarker)) {
                    "Не удалось завершить публикацию committed-маркера."
                }
                syncDirectory(journal)
                onCommitted()
                return
            }
            // A partial write is not a commit. The pending marker and rollback evidence
            // are still authoritative, so discard only this owned temporary marker and retry.
            check(Files.deleteIfExists(temporary.toPath())) {
                "Не удалось удалить неполный временный committed-маркер."
            }
            syncDirectory(journal)
        }
        writeNewDurableMarker(temporary)
        check(temporary.renameTo(committedMarker)) {
            "Не удалось зафиксировать завершение восстановления; журнал сохранён."
        }
        syncDirectory(journal)
        onCommitted()
    }

    /** Re-publish an already-confirmed commit after cleanup removed its marker. */
    private fun republishCommittedMarkerAfterCleanupFailure() {
        if (!pathExistsNoFollow(journal.toPath())) {
            check(journal.mkdirs()) { "Не удалось восстановить каталог журнала завершения." }
            // Do not fsync the parent before the durable commit marker exists in the new directory.
            // If this barrier fails, the marker must remain available for the next recovery pass.
        }
        if (Files.isSymbolicLink(journal.toPath()) || !Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог журнала завершения небезопасен; committed-маркер не восстановлен.")
        }
        if (pathExistsNoFollow(committedMarker.toPath())) {
            validateCommittedMarker()
            syncDirectory(journal)
            return
        }
        val temporary = File(journal, "$COMMITTED_MARKER.republish.tmp")
        writeNewDurableMarker(temporary)
        runtimeHooks.beforeCommittedMarkerRepublishRename()
        check(temporary.renameTo(committedMarker)) { "Не удалось повторно опубликовать committed-маркер." }
        syncDirectory(journal)
        syncDirectory(app.noBackupFilesDir)
    }

    private fun writeNewDurableMarker(file: File) {
        val bytes = COMMITTED_VALUE.toByteArray(Charsets.UTF_8)
        FileChannel.open(
            file.toPath(),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE
        ).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
    }

    /** Read at most the sentinel limit plus one byte from an untrusted marker file. */
    private fun readBoundedMarker(file: File, maximumBytes: Int): String? {
        val bytes = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(maximumBytes + 1)
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read < 0) break
                if (read > 0) count += read
            }
            if (count > maximumBytes) return null
            buffer.copyOf(count)
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private fun markerMatches(file: File, expected: String): Boolean {
        val expectedBytes = expected.toByteArray(Charsets.UTF_8)
        val actual = readBoundedMarker(file, expectedBytes.size)?.toByteArray(Charsets.UTF_8) ?: return false
        return actual.contentEquals(expectedBytes)
    }

    /**
     * Validate the rollback-generation marker before commit. Accepts the legacy V2 and current V3
     * marker values. This validator does not describe or guarantee post-commit cleanup ordering;
     * [cleanupCommittedJournal] owns that lifecycle and its retry barriers. A missing marker is
     * valid only for a markerless committed-cleanup retry.
     */
    private fun validatePendingMarker() {
        if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Отметка начала восстановления отсутствует или небезопасна; commit запрещён.")
        }
        if (readBoundedMarker(
                marker,
                maxOf("GLAFIRA_RESTORE_ROLLBACK_V2".length, "GLAFIRA_RESTORE_ROLLBACK_V3".length)
            )?.trim() !in setOf(
                "GLAFIRA_RESTORE_ROLLBACK_V2",
                "GLAFIRA_RESTORE_ROLLBACK_V3"
            )
        ) {
            throw IOException("Некорректная отметка начала восстановления; commit запрещён.")
        }
    }

    private fun validateCommittedMarker() {
        if (!Files.isRegularFile(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Отметка завершения восстановления отсутствует или небезопасна; журнал сохранён.")
        }
        if (!markerMatches(committedMarker, COMMITTED_VALUE)) {
            throw IOException("Некорректная отметка завершения восстановления; журнал сохранён.")
        }
    }

    private fun cleanupCommittedJournal(
        onSnapshotCleaned: () -> Unit = {},
        snapshotAlreadyDurable: Boolean = false
    ) {
        validateCommittedMarker()
        // Reconfirm durability even when this cleanup path reuses an existing commit marker.
        // Rollback evidence and its Keystore key must not be deleted before this barrier.
        syncDirectory(journal)
        runtimeHooks.beforeCommittedJournalCleanup()
        val pendingMarkerVersion = if (pathExistsNoFollow(marker.toPath())) {
            validatePendingMarker()
            readBoundedMarker(
                marker,
                maxOf("GLAFIRA_RESTORE_ROLLBACK_V2".length, "GLAFIRA_RESTORE_ROLLBACK_V3".length)
            )?.trim() ?: throw IOException("Маркер восстановления слишком велик или не читается; журнал сохранён.")
        } else null
        val journalCipher = if (pendingMarkerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3") {
            rollbackCipherForJournal()
        } else null
        // Validate the complete allowlist before deleting rollback evidence or a Keystore key.
        // Once the pending marker is gone, a leftover alias is metadata only; never use it to
        // select or delete a key during committed-cleanup retry.
        val allowedJournalEntries = buildSet {
            add(COMMITTED_MARKER)
            add(safetyArchive.name)
            add(safetyDatabase.name)
            if (pendingMarkerVersion != null) add(JOURNAL_MARKER)
            if (pendingMarkerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3" || pendingMarkerVersion == null) {
                add(rollbackKeyAliasMarker.name)
            }
        }
        val unexpectedJournalEntries = Files.newDirectoryStream(journal.toPath()).use { entries ->
            entries.map { it.fileName.toString() }.filterNot { it in allowedJournalEntries }.toList()
        }
        if (unexpectedJournalEntries.isNotEmpty()) {
            throw IOException("В журнале восстановления обнаружены неизвестные данные; откатные данные сохранены: " +
                unexpectedJournalEntries.joinToString())
        }
        if (pendingMarkerVersion == null && pathExistsNoFollow(rollbackKeyAliasMarker.toPath()) &&
            (Files.isSymbolicLink(rollbackKeyAliasMarker.toPath()) ||
                !Files.isRegularFile(rollbackKeyAliasMarker.toPath(), LinkOption.NOFOLLOW_LINKS))
        ) {
            throw IOException("Остаточный идентификатор ключа отката небезопасен; committed-журнал сохранён.")
        }
        // Authenticate ownership before deleting a V3 Keystore key. V2 journals never owned
        // a rollback key, and a retry after pending-marker removal must not guess an alias.
        var authenticatedJournalCipher: GlafiraRollbackSnapshotCipher? = null
        if (journalCipher != null && journalCipher.keyExists()) {
            if (!Files.isRegularFile(safetyDatabase.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Снимок отката отсутствует или небезопасен; ключ и committed-журнал сохранены.")
            }
            val verificationSnapshot = File(app.cacheDir, "glafira-committed-rollback-verify-${UUID.randomUUID()}.tmp")
            var verificationFailure: Throwable? = null
            try {
                journalCipher.decrypt(safetyDatabase, verificationSnapshot)
                taskStore.verifyConsistentSnapshot(verificationSnapshot)
            } catch (error: Throwable) {
                verificationFailure = error
            }
            try {
                if (pathExistsNoFollow(verificationSnapshot.toPath())) {
                    check(verificationSnapshot.delete()) { "Не удалось удалить временный проверочный снимок отката." }
                }
            } catch (cleanup: Throwable) {
                if (verificationFailure != null) verificationFailure.addSuppressed(cleanup) else verificationFailure = cleanup
            }
            verificationFailure?.let {
                throw IOException("Ключ отката не подтверждён снимком журнала; committed-журнал сохранён.", it)
            }
            authenticatedJournalCipher = journalCipher
        }
        // Remove/validate plaintext staging before deleting the only key that can decrypt
        // rollback evidence. Unknown staging data must never strand an unreadable rollback DB.
        val portableSnapshotDirectory = File(app.filesDir, ".glafira-core-snapshot")
        if (!snapshotAlreadyDurable || pathExistsNoFollow(portableSnapshotDirectory.toPath())) {
            deleteCommittedPortableSnapshot(onSnapshotCleaned)
        }
        authenticatedJournalCipher?.deleteKey()
        check(!safetyArchive.exists() || safetyArchive.delete()) {
            "Не удалось удалить архив отката; журнал завершения сохранён."
        }
        check(!safetyDatabase.exists() || safetyDatabase.delete()) {
            "Не удалось удалить снимок отката; журнал завершения сохранён."
        }
        syncDirectory(journal)
        if (pendingMarkerVersion != null) {
            check(!marker.exists() || marker.delete()) {
                "Не удалось удалить маркер восстановления; маркер завершения сохранён."
            }
        }
        if (pathExistsNoFollow(rollbackKeyAliasMarker.toPath())) {
            check(Files.deleteIfExists(rollbackKeyAliasMarker.toPath())) {
                "Не удалось удалить идентификатор ключа отката; маркер завершения сохранён."
            }
        }
        syncDirectory(journal)
        val committedPath = committedMarker.toPath()
        val hasUnexpectedJournalEntries = Files.newDirectoryStream(journal.toPath()).use { entries ->
            entries.any { it != committedPath }
        }
        if (hasUnexpectedJournalEntries) {
            throw IOException("В журнале восстановления остались неизвестные данные; маркер завершения сохранён.")
        }
        check(Files.deleteIfExists(committedPath)) { "Не удалось удалить маркер завершения восстановления." }
        try {
            syncDirectory(journal)
            runtimeHooks.beforeCommittedJournalDirectoryDelete()
            Files.delete(journal.toPath())
            syncDirectory(app.noBackupFilesDir)
        } catch (cleanupFailure: Exception) {
            try {
                republishCommittedMarkerAfterCleanupFailure()
            } catch (markerRestoreFailure: Exception) {
                cleanupFailure.addSuppressed(markerRestoreFailure)
            }
            throw cleanupFailure
        }
    }

    /**
     * Best-effort restore-finally cleanup. Delete only the known regular export and remove
     * the directory only when empty; never follow links or recursively delete unknown data.
     */
    private fun requireSafeFilesDirectory() {
        val root = app.filesDir.toPath().toAbsolutePath().normalize()
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Корневой каталог данных приложения заменён ссылкой или не является каталогом; очистка остановлена.")
        }
    }

    /**
     * Unlink the known plaintext export before exact-file-set safety restore, but defer
     * directory fsync/removal until the original Core database has been installed.
     * The pending journal makes an interrupted unlink retryable after process restart.
     */
    private fun removeKnownPortableSnapshotExportBeforeRollback() {
        requireSafeFilesDirectory()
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
        }
        val unexpected = Files.newDirectoryStream(directory).use { entries ->
            entries.map { it.fileName.toString() }.toList()
        }
        if (unexpected.isNotEmpty()) {
            throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные: " +
                unexpected.joinToString() + ".")
        }
    }

    private fun cleanupPortableSnapshotPreservingUnexpected(onSnapshotCleaned: () -> Unit = {}) {
        requireSafeFilesDirectory()
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (!pathExistsNoFollow(directory)) {
            // A prior attempt may have removed the directory but failed to sync filesDir.
            // Reconfirm the parent durability barrier before reporting cleanup complete.
            syncDirectory(app.filesDir)
            onSnapshotCleaned()
            return
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        if (pathExistsNoFollow(export)) {
            if (Files.isSymbolicLink(export) || !Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            Files.delete(export)
        }
        // Retry the directory durability barrier even when the known export was already
        // unlinked by an earlier attempt; do this before preserving unexpected siblings.
        syncDirectory(directory.toFile())
        val empty = Files.newDirectoryStream(directory).use { entries -> !entries.iterator().hasNext() }
        if (empty) {
            Files.delete(directory)
            syncDirectory(app.filesDir)
        }
        if (!pathExistsNoFollow(directory)) onSnapshotCleaned()
    }

    /** Remove the known plaintext export first, then reject unexpected siblings without deleting them. */
    private fun deleteCommittedPortableSnapshot(onSnapshotCleaned: () -> Unit = {}) {
        requireSafeFilesDirectory()
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (!pathExistsNoFollow(directory)) {
            syncDirectory(app.filesDir)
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
        // The export is a known plaintext artifact and is safe to remove even when
        // unrelated siblings require the directory and recovery journal to be preserved.
        if (exportExists) {
            Files.delete(export)
        }
        // A previous unlink may have succeeded before its directory fsync failed. Retry
        // that fsync even when the export is now absent and unknown siblings remain.
        syncDirectory(directory.toFile())
        val unexpectedEntries = Files.newDirectoryStream(directory).use { entries ->
            entries.map { it.fileName.toString() }.toList()
        }
        if (unexpectedEntries.isNotEmpty()) {
            throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные: " +
                unexpectedEntries.joinToString() + ".")
        }
        Files.delete(directory)
        // Report cleanup only after the parent directory sync makes the deletion durable.
        syncDirectory(app.filesDir)
        onSnapshotCleaned()
    }

    /** Make restored payload and directory entries durable before publishing COMMITTED_MARKER. */
    private fun syncRestoredFiles() {
        // BackupArchive syncs each replaced file and changed parent directory as it writes.
        // Only the allowlisted SharedPreferences file is mutated outside filesDir here.
        val preferencesDirectory = File(app.applicationInfo.dataDir, "shared_prefs")
        val preferencesDirectoryPath = preferencesDirectory.toPath()
        if (pathExistsNoFollow(preferencesDirectoryPath) &&
            (Files.isSymbolicLink(preferencesDirectoryPath) ||
                !Files.isDirectory(preferencesDirectoryPath, LinkOption.NOFOLLOW_LINKS))
        ) {
            throw IOException("Каталог восстановленных настроек небезопасен; Core остаётся заблокирован.")
        }
        val preferencesFile = File(preferencesDirectory, "glafira_prefs.xml")
        if (pathExistsNoFollow(preferencesFile.toPath())) {
            if (Files.isSymbolicLink(preferencesFile.toPath()) ||
                !Files.isRegularFile(preferencesFile.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Файл восстановленных настроек небезопасен; Core остаётся заблокирован.")
            }
            runtimeHooks.beforeRestoredPreferencesFileSync(preferencesFile)
            sync(preferencesFile)
            syncDirectory(preferencesDirectory)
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

    private fun addSuppressedIfNotReachable(target: Throwable, candidate: Throwable) {
        if (target === candidate) return
        val visited = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<Throwable, Boolean>()
        )
        fun contains(error: Throwable): Boolean {
            if (!visited.add(error)) return false
            if (error === candidate) return true
            if (error.suppressed.any(::contains)) return true
            return error.cause?.let(::contains) == true
        }
        if (!contains(target)) target.addSuppressed(candidate)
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
        private const val MARKERLESS_CLEANUP_MARKER = ".glafira-restore-cleanup.pending"
        private const val MARKERLESS_CLEANUP_VALUE = "GLAFIRA_RESTORE_MARKERLESS_CLEANUP_V1"
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        fun hasInterruptedRestore(context: Context): Boolean {
            val app = context.applicationContext
            return runCatching {
                val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
                if (pathExistsNoFollow(journal.toPath()) && Files.isSymbolicLink(journal.toPath())) {
                    return@runCatching true
                }
                val marker = File(journal, JOURNAL_MARKER)
                val committed = File(journal, COMMITTED_MARKER)
                if (pathExistsNoFollow(marker.toPath()) || pathExistsNoFollow(committed.toPath())) {
                    return@runCatching true
                }
                // Even an empty journal is evidence of interrupted preparation: a crash
                // may occur after mkdir and before the first artifact is published.
                if (pathExistsNoFollow(journal.toPath())) return@runCatching true
                val stale = app.cacheDir.listFiles { file ->
                    (file.name.startsWith("glafira-rollback-recovery-") ||
                        file.name.startsWith("glafira-committed-rollback-verify-") ||
                        file.name.startsWith("glafira-uncommitted-rollback-verify-")) &&
                        file.name.endsWith(".tmp")
                } ?: throw IOException("Не удалось проверить каталог временных снимков восстановления.")
                val portableSnapshotDirectory = File(app.filesDir, ".glafira-core-snapshot")
                val markerlessCleanup = File(app.noBackupFilesDir, MARKERLESS_CLEANUP_MARKER)
                val markerlessCleanupTemporary = File(
                    app.noBackupFilesDir,
                    "$MARKERLESS_CLEANUP_MARKER.tmp"
                )
                stale.any { pathExistsNoFollow(it.toPath()) } ||
                    pathExistsNoFollow(markerlessCleanup.toPath()) ||
                    pathExistsNoFollow(markerlessCleanupTemporary.toPath()) ||
                    BackupArchive.hasRestoreReplacementTemps(app) ||
                    pathExistsNoFollow(portableSnapshotDirectory.toPath())
            }.getOrDefault(true)
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
