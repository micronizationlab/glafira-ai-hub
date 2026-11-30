package com.micronizationlab.glafira

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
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
    fun beforePortableSnapshotExport() = Unit
    fun afterCommittedMarkerRename() = Unit
    fun safePreferencesFile(context: Context): File =
        File(File(context.applicationInfo.dataDir, "shared_prefs"), "glafira_prefs.xml")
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
                    // Never recursively delete staging data that this restore did not create.
                    // The committed journal remains available if cleanup cannot be completed.
                    runCatching { cleanupPortableSnapshotPreservingUnexpected() }
                }
            } }
        }
    }

    private fun createArchive(passphrase: CharArray): File {
        val directory = File(app.filesDir, ".glafira-core-snapshot")
        if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) deleteTreeWithoutFollowingLinks(directory.toPath())
        check(directory.mkdirs())
        return try {
            runtimeHooks.beforePortableSnapshotExport()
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
        if (Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            deleteTreeWithoutFollowingLinks(journal.toPath())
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
        val stale = app.cacheDir.listFiles { file ->
            file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
        }.orEmpty()
        stale.forEach { file ->
            check(!file.exists() || file.delete()) {
                "Не удалось удалить временный расшифрованный снимок; Core остаётся заблокирован."
            }
        }
    }

    private fun recoverInterruptedRestore(
        passphrase: CharArray,
        onCommitted: () -> Unit = {}
    ): GlafiraBackupRecoveryResult {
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
        FileOutputStream(temporary).use {
            it.write(COMMITTED_VALUE.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        check(temporary.renameTo(committedMarker)) {
            "Не удалось зафиксировать завершение восстановления; журнал сохранён."
        }
        runtimeHooks.afterCommittedMarkerRename()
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
        // Remove only the known decrypted export. Unknown siblings and unsafe replacements
        // must keep the committed journal in place for a later owner recovery.
        deleteCommittedPortableSnapshot()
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

    /**
     * Best-effort restore-finally cleanup. Remove only the known regular plaintext export;
     * preserve unexpected siblings and never follow a symlink or recursively erase staging.
     */
    private fun cleanupPortableSnapshotPreservingUnexpected() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние каталога переносимого снимка Core.")
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        if (Files.exists(export, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(export) || !Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            Files.delete(export)
            syncDirectory(directory.toFile())
        } else if (!Files.notExists(export, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние файла снимка Core.")
        }
        val empty = Files.newDirectoryStream(directory).use { entries -> !entries.iterator().hasNext() }
        if (empty) {
            Files.delete(directory)
            syncDirectory(app.filesDir)
        }
    }

    /** Committed cleanup is stricter: unknown siblings keep rollback evidence and Core blocked. */
    private fun deleteCommittedPortableSnapshot() {
        val directory = File(app.filesDir, ".glafira-core-snapshot").toPath().toAbsolutePath().normalize()
        val export = File(app.filesDir, GlafiraPortableCoreSnapshot.PATH).toPath().toAbsolutePath().normalize()
        if (export.parent != directory) throw IOException("Некорректный путь переносимого снимка Core.")
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
            syncDirectory(app.filesDir)
            return
        }
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние каталога незашифрованного снимка Core.")
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Каталог переносимого снимка Core заменён ссылкой или файлом.")
        }
        if (Files.exists(export, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(export) || !Files.isRegularFile(export, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Файл переносимого снимка Core заменён ссылкой или каталогом.")
            }
            Files.delete(export)
            syncDirectory(directory.toFile())
        } else if (!Files.notExists(export, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Не удалось определить состояние файла снимка Core.")
        }
        val empty = Files.newDirectoryStream(directory).use { entries -> !entries.iterator().hasNext() }
        if (!empty) {
            throw IOException("В каталоге переносимого снимка Core обнаружены посторонние данные; журнал завершения сохранён.")
        }
        Files.delete(directory)
        syncDirectory(app.filesDir)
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
            if (Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.exists(committed.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return true
            val stale = app.cacheDir.listFiles { file ->
                file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
            }.orEmpty()
            return stale.any { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
        }
    }
}

/** Reuse the runtime's store, so maintenance and ordinary queue operations share the same monitor. */
internal suspend fun <T> withCoreBackupCoordinator(context: Context, block: suspend (GlafiraCoreBackupCoordinator) -> T): T =
    block(GlafiraCoreBackupCoordinator(context, GlafiraCoreRuntimeOwner.get(context).taskStore))
