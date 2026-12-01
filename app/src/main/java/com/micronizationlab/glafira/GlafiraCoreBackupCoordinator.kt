package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

class CommittedRestoreCleanupPendingException(
    val verification: BackupVerification,
    cause: Throwable
) : java.io.IOException(
    "Восстановление завершено, но очистка журнала ожидает recovery; Core остаётся заблокирован.",
    cause
)

enum class GlafiraBackupRecoveryResult {
    NO_RECOVERY_NEEDED,
    ROLLBACK_COMPLETED,
    COMMITTED_CLEANUP_COMPLETED
}

/** Runtime boundary used by backup maintenance. The production implementation pauses pending delivery and the Core runtime. Only tests that explicitly inject fixture-local hooks bypass those production side effects; tests using the public two-argument constructor still exercise the real pause behavior. */
internal interface GlafiraBackupRuntimeHooks {
    suspend fun <T> withPaused(block: () -> T): T
    fun pauseForRestore(context: Context)
    fun beforeCommittedJournalCleanup()
    fun beforeCommittedMarkerDirectorySync() = Unit
    fun safePreferencesFile(context: Context): File
    /** Test seam invoked only after the exact preferences file has been fsynced. */
    fun afterPreferencesFileSync(file: File) = Unit
}

private object ProductionGlafiraBackupRuntimeHooks : GlafiraBackupRuntimeHooks {
    override suspend fun <T> withPaused(block: () -> T): T = PendingDeliveryRuntime.withPaused(block)
    override fun pauseForRestore(context: Context) = GlafiraCoreRuntimeOwner.pauseForRestore(context)
    override fun beforeCommittedJournalCleanup() = Unit
    override fun safePreferencesFile(context: Context): File = File(File(context.applicationInfo.dataDir, "shared_prefs"), "glafira_prefs.xml")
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
    private val rollbackKeyAliasMarker get() = File(journal, "rollback-key-alias")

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

    suspend fun recover(passphrase: CharArray): GlafiraBackupRecoveryResult =
        GlafiraCoreMaintenanceGate.withExclusive {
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
                    try {
                        val verification = BackupArchive.restore(app, selected, passphrase) { changedPaths ->
                            syncRestoredFiles(changedPaths)
                        }
                        completedVerification = verification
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
                        var recoveryConfirmedCommit = false
                        val cleanupSucceeded = try {
                            recoverInterruptedRestore(passphrase) {
                                recoveryConfirmedCommit = true
                            }
                            !marker.exists() && !committedMarker.exists()
                        } catch (rollback: Exception) {
                            error.addSuppressed(rollback)
                            false
                        }
                        // A marker seen here belongs to this attempt: any previous journal was
                        // recovered before the selected archive was read. Successful re-sync and
                        // cleanup therefore confirm this attempt's durable commit.
                        // Once this attempt's commit marker was fsynced, cleanup failure is
                        // not a restore failure: the selected data is committed. Leave the durable
                        // journal for the next recovery pass and report the verified restore result.
                        // A marker whose first directory fsync failed is different: it must be
                        // re-confirmed by recovery before success can be reported.
                        if (committedThisAttempt || recoveryConfirmedCommit ||
                            (commitMarkerNeedsReconfirmation && cleanupSucceeded)
                        ) {
                            val verification = completedVerification ?: throw error
                            if (!cleanupSucceeded) {
                                throw CommittedRestoreCleanupPendingException(verification, error)
                            }
                            verification
                        } else throw error
                    }
                } finally {
                    selected.delete()
                    File(app.filesDir, ".glafira-core-snapshot").deleteRecursively()
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val directory = File(app.filesDir, ".glafira-core-snapshot")
        if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) deleteTreeWithoutFollowingLinks(directory.toPath())
        check(directory.mkdirs())
        return try {
            portable.exportTo(File(app.filesDir, GlafiraPortableCoreSnapshot.PATH))
            BackupArchive.create(app, passphrase)
        } finally {
            if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                deleteTreeWithoutFollowingLinks(directory.toPath())
            }
        }
    }

    internal fun prepareRollback(passphrase: CharArray) {
        requireSafeJournalDirectory()
        check(!Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.exists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) { "Незавершённый журнал восстановления должен быть обработан до подготовки нового отката." }
        // A process can die before publishing the staged journal. Reclaim only
        // uniquely named staging directories while the Core/file-maintenance locks are held.
        cleanupAbandonedRollbackStagingDirectories()
        if (Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            deleteTreeWithoutFollowingLinks(journal.toPath())
            syncDirectory(app.noBackupFilesDir)
        }

        // Never expose a partially written journal at the live recovery path. A process
        // death before the atomic rename leaves only an inert staging directory; recovery
        // continues to see either no journal or a complete V3 journal with all evidence.
        val stagingJournal = File(
            app.noBackupFilesDir,
            ".$JOURNAL_DIRECTORY.staging-${UUID.randomUUID()}"
        )
        check(stagingJournal.mkdir()) { "Не удалось создать временный каталог журнала отката." }
        val rollbackKeyExistedBefore = rollbackCipher.keyExists()
        var published = false
        try {
            writeRollbackKeyAlias(stagingJournal)
            val stagedDatabase = File(stagingJournal, "database.db")
            synchronized(taskStore) {
                val consistentDatabase = taskStore.prepareConsistentSnapshotSource()
                sync(consistentDatabase)
                rollbackCipher.encrypt(consistentDatabase, stagedDatabase)
            }
            sync(stagedDatabase)
            val archive = BackupArchive.create(app, passphrase)
            val stagedArchive = File(stagingJournal, "files.glb")
            try {
                archive.copyTo(stagedArchive, overwrite = false)
                sync(stagedArchive)
            } finally {
                archive.delete()
            }
            val pendingMarker = File(stagingJournal, "$JOURNAL_MARKER.tmp")
            FileOutputStream(pendingMarker).use {
                it.write("GLAFIRA_RESTORE_ROLLBACK_V3".toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(pendingMarker.renameTo(File(stagingJournal, JOURNAL_MARKER)))
            syncDirectory(stagingJournal)
            check(stagingJournal.renameTo(journal)) {
                "Не удалось атомарно опубликовать полный журнал восстановления."
            }
            published = true
            syncDirectory(app.noBackupFilesDir)
        } catch (error: Exception) {
            if (!published) {
                try {
                    if (Files.exists(stagingJournal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        deleteTreeWithoutFollowingLinks(stagingJournal.toPath())
                    }
                    // Do not delete a pre-existing alias: another interrupted staging
                    // generation may still own it. A newly created key is safe to discard.
                    if (!rollbackKeyExistedBefore &&
                        !Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
                    ) {
                        rollbackCipher.deleteKey()
                    }
                } catch (cleanup: Exception) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
        }
    }

    private fun writeRollbackKeyAlias(directory: File) {
        val aliasMarker = File(directory, "rollback-key-alias")
        val temporary = File(directory, "rollback-key-alias.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(rollbackCipher.keyAlias.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        check(temporary.renameTo(aliasMarker)) {
            "Не удалось сохранить идентификатор ключа отката."
        }
        syncDirectory(directory)
    }

    private fun rollbackCipherForJournal(): GlafiraRollbackSnapshotCipher {
        if (!Files.exists(rollbackKeyAliasMarker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            // Legacy V3 journals were encrypted with the stable installation alias.
            // V2 journals are plaintext and cleanup must never delete any Keystore key.
            return GlafiraRollbackSnapshotCipher(GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS)
        }
        if (Files.isSymbolicLink(rollbackKeyAliasMarker.toPath()) ||
            !Files.isRegularFile(rollbackKeyAliasMarker.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("Идентификатор ключа отката небезопасен; журнал сохранён.")
        }
        val alias = rollbackKeyAliasMarker.readText(Charsets.UTF_8)
        if (alias.isBlank() || alias.length > 180 ||
            !alias.matches(Regex("[A-Za-z0-9_.-]{1,180}"))
        ) {
            throw IOException("Идентификатор ключа отката повреждён; журнал сохранён.")
        }
        // The journal alias is only a Keystore lookup hint, not proof of ownership.
        // Callers must authenticate the encrypted rollback snapshot before deleting
        // this key. This also lets a different coordinator instance recover the writer's key.
        return GlafiraRollbackSnapshotCipher(alias)
    }

    private fun cleanupStaleDecryptedRollbackSnapshots() {
        // Both rollback recovery and committed-key verification decrypt the database
        // into cache. A process death can leave either plaintext file behind.
        val stale = app.cacheDir.listFiles { file ->
            file.name.endsWith(".tmp") && (
                file.name.startsWith("glafira-rollback-recovery-") ||
                    file.name.startsWith("glafira-committed-rollback-verify-")
                )
        }.orEmpty()
        stale.forEach { file ->
            check(!Files.isSymbolicLink(file.toPath()) &&
                (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.delete())
            ) {
                "Не удалось удалить временный расшифрованный снимок; Core остаётся заблокирован."
            }
        }
    }

    /** Remove only unpublished staging directories owned by this coordinator. */
    private fun cleanupAbandonedRollbackStagingDirectories() {
        val staging = app.noBackupFilesDir.listFiles { file ->
            file.name.startsWith(".$JOURNAL_DIRECTORY.staging-")
        }.orEmpty()
        var removed = false
        staging.forEach { directory ->
            val path = directory.toPath()
            check(!Files.isSymbolicLink(path) &&
                Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
            ) { "Небезопасный staging-каталог отката; Core заблокирован." }
            deleteTreeWithoutFollowingLinks(path)
            removed = true
        }
        if (removed) syncDirectory(app.noBackupFilesDir)
    }

    private fun recoverInterruptedRestore(
        passphrase: CharArray,
        onCommitted: () -> Unit = {}
    ): GlafiraBackupRecoveryResult {
        // Even when the journal directory is already absent, retry the parent fsync:
        // a prior process may have removed the directory and died before making that
        // removal durable.
        if (!Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            cleanupStaleDecryptedRollbackSnapshots()
            syncDirectory(app.noBackupFilesDir)
            return GlafiraBackupRecoveryResult.NO_RECOVERY_NEEDED
        }
        requireSafeJournalDirectory()
        cleanupStaleDecryptedRollbackSnapshots()
        if (Files.exists(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(Files.isRegularFile(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(committedMarker.toPath())
            ) { "Небезопасный маркер завершения восстановления; Core заблокирован." }
            // Re-sync this exact journal before deleting rollback evidence, including
            // when recovery runs through a newly constructed coordinator. Keep the same
            // fault-injection seam on both the initial publication and recovery retry.
            runtimeHooks.beforeCommittedMarkerDirectorySync()
            syncDirectory(journal)
            onCommitted()
            cleanupCommittedJournal()
            return GlafiraBackupRecoveryResult.COMMITTED_CLEANUP_COMPLETED
        }
        if (!Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            // A markerless journal is not automatically clean: cleanup may have
            // removed its markers and then been interrupted. Only an empty directory
            // is safe to finish deleting; unknown children remain recovery evidence.
            val remaining = journal.listFiles()
                ?: throw IOException("Не удалось проверить содержимое журнала восстановления; Core заблокирован.")
            check(remaining.isEmpty()) {
                "Журнал восстановления не содержит маркера, но сохраняет данные; Core заблокирован."
            }
            check(journal.delete()) {
                "Не удалось удалить пустой журнал восстановления; Core заблокирован."
            }
            syncDirectory(app.noBackupFilesDir)
            return GlafiraBackupRecoveryResult.NO_RECOVERY_NEEDED
        }
        check(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(marker.toPath())
        ) { "Небезопасный маркер отката; Core заблокирован." }
        require(safetyArchive.isFile && safetyDatabase.isFile) { "Повреждён журнал восстановления; Core заблокирован." }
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
            if (encryptedRollback) rollbackCipherForJournal().decrypt(safetyDatabase, rollbackDatabase)
            taskStore.verifyConsistentSnapshot(rollbackDatabase)
            BackupArchive.verify(app, safetyArchive, passphrase)
            BackupArchive.restore(app, safetyArchive, passphrase) { changedPaths ->
                // Only files changed by this archive are synced. Unrelated retained files
                // (including read-only .tmp files) must not be opened or block recovery.
                syncRestoredFiles(changedPaths)
            }
            taskStore.restoreConsistentSnapshot(rollbackDatabase)
            runtimeHooks.pauseForRestore(app)
            checkpointDatabase()
            clearJournal()
            return GlafiraBackupRecoveryResult.ROLLBACK_COMPLETED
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
        if (committedMarker.exists()) {
            runtimeHooks.beforeCommittedMarkerDirectorySync()
            syncDirectory(journal)
            onCommitted()
            return
        }
        val temporary = File(journal, "$COMMITTED_MARKER.tmp")
        // CREATE_NEW is atomic and does not follow an existing symlink. Never truncate
        // an attacker-controlled or stale temporary marker before validating ownership.
        FileChannel.open(
            temporary.toPath(),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE
        ).use { channel ->
            val bytes = ByteBuffer.wrap(COMMITTED_VALUE.toByteArray(Charsets.UTF_8))
            while (bytes.hasRemaining()) channel.write(bytes)
            channel.force(true)
        }
        check(temporary.renameTo(committedMarker)) {
            "Не удалось зафиксировать завершение восстановления; журнал сохранён."
        }
        runtimeHooks.beforeCommittedMarkerDirectorySync()
        syncDirectory(journal)
        onCommitted()
    }

    /** Idempotent after the durable commit marker; never discards that marker on partial cleanup. */
    private fun requireSafeJournalDirectory() {
        val path = journal.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        check(!Files.isSymbolicLink(path) && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            "Небезопасный каталог журнала восстановления; Core заблокирован."
        }
    }

    private fun cleanupCommittedJournal() {
        requireSafeJournalDirectory()
        require(Files.isRegularFile(committedMarker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(committedMarker.toPath()) &&
            committedMarker.readText(Charsets.UTF_8) == COMMITTED_VALUE
        ) {
            "Некорректная отметка завершения восстановления; журнал сохранён."
        }
        // Validate the pending marker before deleting any rollback evidence. A dangling or
        // redirected marker must never be interpreted as V3 ownership of a Keystore key.
        val pendingMarkerVersion = if (Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(marker.toPath())
            ) { "Небезопасный маркер отката; журнал завершения сохранён." }
            marker.readText(Charsets.UTF_8).trim().also { version ->
                require(version == "GLAFIRA_RESTORE_ROLLBACK_V2" ||
                    version == "GLAFIRA_RESTORE_ROLLBACK_V3"
                ) { "Неподдерживаемая версия маркера отката; журнал завершения сохранён." }
            }
        } else null
        val committedRollbackCipher = if (pendingMarkerVersion == "GLAFIRA_RESTORE_ROLLBACK_V3") {
            rollbackCipherForJournal().also { cipher ->
                // A plaintext alias marker alone must never authorize deleting a Keystore key.
                // Authenticate the journal's encrypted SQLite snapshot with that exact key.
                // If the key is already absent, a prior committed cleanup may have deleted it
                // before process death; committed state makes the remaining cleanup safe.
                if (cipher.keyExists()) {
                    val verificationSnapshot = File(
                        app.cacheDir,
                        "glafira-committed-rollback-verify-${UUID.randomUUID()}.tmp"
                    )
                    var verificationFailure: Throwable? = null
                    try {
                        cipher.decrypt(safetyDatabase, verificationSnapshot)
                        taskStore.verifyConsistentSnapshot(verificationSnapshot)
                    } catch (error: Throwable) {
                        verificationFailure = error
                    }
                    try {
                        check(!verificationSnapshot.exists() || verificationSnapshot.delete()) {
                            "Не удалось удалить временный проверочный снимок отката; журнал сохранён."
                        }
                    } catch (cleanup: Throwable) {
                        val primary = verificationFailure
                        if (primary != null) primary.addSuppressed(cleanup) else verificationFailure = cleanup
                    }
                    verificationFailure?.let {
                        throw IOException("Ключ отката не подтверждён зашифрованным снимком журнала; журнал сохранён.", it)
                    }
                    // Delete only after the encrypted snapshot proves this key owns the journal.
                    // Do this before deleting the snapshot so a retry after process death can
                    // distinguish an already-deleted key from an unverified live alias.
                    cipher.deleteKey()
                }
            }
        } else null
        runtimeHooks.beforeCommittedJournalCleanup()
        // A process can die after COMMITTED is durable but before restore's finally block.
        // The portable Core JSON contains decrypted task/result fields, so committed recovery
        // must remove it before deleting the marker that authorizes this retry.
        val snapshotDirectory = File(app.filesDir, ".glafira-core-snapshot")
        if (Files.exists(snapshotDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(!Files.isSymbolicLink(snapshotDirectory.toPath()) &&
                Files.isDirectory(snapshotDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) { "Небезопасный каталог открытого снимка Core; журнал завершения сохранён." }
            deleteTreeWithoutFollowingLinks(snapshotDirectory.toPath())
        }
        // Also fsync on retries where the directory is already absent: a previous process
        // may have died after unlinking it but before making that removal durable.
        syncDirectory(app.filesDir)
        check(!safetyArchive.exists() || safetyArchive.delete()) {
            "Не удалось удалить архив отката; журнал завершения сохранён."
        }
        check(!safetyDatabase.exists() || safetyDatabase.delete()) {
            "Не удалось удалить снимок отката; журнал завершения сохранён."
        }
        syncDirectory(journal)
        // V2 journals contain a plaintext SQLite snapshot and never owned a rollback key.
        // Only delete a key when a V3 pending marker proves this journal used encrypted rollback.
        // If the pending marker is already gone, a previous cleanup pass already handled key
        // ownership; do not guess from the receiving coordinator's injected cipher.
        // The authenticated V3 key was deleted before its encrypted snapshot.
        // A retry may observe the key already absent and safely finish committed cleanup.
        if (pendingMarkerVersion != null) check(marker.delete()) {
            "Не удалось удалить маркер восстановления; маркер завершения сохранён."
        }
        syncDirectory(journal)
        check(committedMarker.delete()) { "Не удалось удалить маркер завершения восстановления." }
        syncDirectory(journal)
        // All rollback evidence and both markers are now durably gone; only empty-directory
        // removal and its parent fsync remain. The restore caller already recorded its commit.
        deleteTreeWithoutFollowingLinks(journal.toPath())
        syncDirectory(app.noBackupFilesDir)
    }

    /** Make only the archive-mutated payload and its directory entries durable. */
    private fun syncRestoredFiles(changedPaths: Set<String>) {
        val filesRoot = app.filesDir.canonicalFile
        val rootPath = filesRoot.toPath().toAbsolutePath().normalize()
        val changedDirectories = linkedSetOf<File>()
        changedPaths.forEach { relative ->
            require(relative.isNotBlank() && !relative.startsWith("/") &&
                relative.split("/").none { it.isBlank() || it == "." || it == ".." }
            ) { "Архив восстановления содержит недопустимый изменённый путь." }
            val candidate = File(filesRoot, relative).toPath().toAbsolutePath().normalize()
            check(candidate.startsWith(rootPath)) { "Путь восстановления вышел за пределы filesDir." }
            var component: java.nio.file.Path? = candidate
            while (component != null && component.startsWith(rootPath)) {
                check(!Files.isSymbolicLink(component)) {
                    "В пути восстановленного файла обнаружена символическая ссылка."
                }
                if (component == rootPath) break
                component = component.parent
            }
            if (Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                sync(candidate.toFile())
            } else {
                check(!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    "Изменённый путь восстановления не является обычным файлом."
                }
            }
            var directory = candidate.parent
            while (directory != null && directory.startsWith(rootPath)) {
                if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    changedDirectories += directory.toFile()
                }
                if (directory == rootPath) break
                directory = directory.parent
            }
        }
        changedDirectories += filesRoot
        changedDirectories.sortedByDescending { it.absolutePath.length }.forEach(::syncDirectory)

        // BackupArchive restores only the safe glafira_prefs preferences file here.
        // Do not scan unrelated files in shared_prefs or the rest of dataDir.
        val preferencesFile = runtimeHooks.safePreferencesFile(app)
        val preferencesRoot = requireNotNull(preferencesFile.parentFile) {
            "Не удалось определить каталог безопасных настроек."
        }
        val dataRoot = requireNotNull(preferencesRoot.parentFile) {
            "Не удалось определить корневой каталог настроек приложения."
        }
        if (Files.exists(preferencesFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(!Files.isSymbolicLink(dataRoot.toPath()) &&
                !Files.isSymbolicLink(preferencesRoot.toPath()) &&
                Files.isRegularFile(preferencesFile.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) { "Файл безопасных настроек восстановления небезопасен." }
            sync(preferencesFile)
            runtimeHooks.afterPreferencesFileSync(preferencesFile)
            syncDirectory(preferencesRoot)
            syncDirectory(dataRoot)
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

    private fun deleteTreeWithoutFollowingLinks(root: Path) {
        check(!Files.isSymbolicLink(root)) { "Refusing to follow a symbolic-link Core snapshot directory." }
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(directory: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(directory)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun sync(file: File) { FileOutputStream(file, true).use { it.fd.sync() } }
    private fun syncDirectory(directory: File) {
        val fd = android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
    }

    companion object {
        private const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
        private const val JOURNAL_DIRECTORY = "glafira-restore-journal"
        private const val JOURNAL_MARKER = "restore.pending"
        private const val COMMITTED_MARKER = "restore.committed"
        private const val COMMITTED_VALUE = "GLAFIRA_RESTORE_COMMITTED_V1"
        // Marker durability is re-confirmed by fsyncing its exact journal directory
        // whenever a committed marker is observed, including from a fresh coordinator.

        fun hasCommittedRestoreCleanup(context: Context): Boolean {
            val app = context.applicationContext
            val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
            if (!Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.isSymbolicLink(journal.toPath())
            ) return false
            val committed = File(journal, COMMITTED_MARKER)
            return Files.isRegularFile(committed.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(committed.toPath()) &&
                runCatching { committed.readText(Charsets.UTF_8) == COMMITTED_VALUE }.getOrDefault(false)
        }

        fun hasInterruptedRestore(context: Context): Boolean {
            val app = context.applicationContext
            val journal = File(app.noBackupFilesDir, JOURNAL_DIRECTORY)
            val journalPath = journal.toPath()
            if (Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS) &&
                (Files.isSymbolicLink(journalPath) ||
                    !Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS))
            ) return true
            val marker = File(journal, JOURNAL_MARKER)
            val committed = File(journal, COMMITTED_MARKER)
            if (Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                // Markerless or empty journals require an explicit recovery pass.
                return true
            }
            val stale = app.cacheDir.listFiles { file ->
                file.name.endsWith(".tmp") && (
                    file.name.startsWith("glafira-rollback-recovery-") ||
                        file.name.startsWith("glafira-committed-rollback-verify-")
                    )
            }.orEmpty()
            val staging = app.noBackupFilesDir.listFiles { file ->
                file.name.startsWith(".$JOURNAL_DIRECTORY.staging-")
            }.orEmpty()
            return stale.any { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) } ||
                staging.any { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
