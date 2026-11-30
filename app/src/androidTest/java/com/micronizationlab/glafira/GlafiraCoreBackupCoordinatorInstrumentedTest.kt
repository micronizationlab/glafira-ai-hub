package com.micronizationlab.glafira
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.system.Os
import android.system.OsConstants
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.SimpleFileVisitor
import java.nio.file.FileVisitResult
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.Path
import java.security.KeyStore
import java.util.UUID
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class GlafiraCoreBackupCoordinatorInstrumentedTest {
    private val appContext: Context = ApplicationProvider.getApplicationContext()
    private lateinit var context: Context
    private lateinit var testRoot: File
    private lateinit var store: GlafiraTaskStore
    private lateinit var rollbackCipher: GlafiraRollbackSnapshotCipher
    private var ownsFixture = false
    private var registeredFixtureKeyAlias = false
    private var createdFixtureRoot = false
    private var createdFixtureStagingRoot = false
    private lateinit var fixtureStagingRoot: File
    private lateinit var testRunId: String
    private var fixtureLifetimeFile: RandomAccessFile? = null
    private var fixtureLifetimeFileLock: java.nio.channels.FileLock? = null
    private inner class FixtureBackupRuntimeHooks : GlafiraBackupRuntimeHooks {
        var failCommittedCleanupOnce = false
        var failCommittedCleanupCount = 0
        var beforeCommittedCleanupAction: (() -> Unit)? = null
        val committedMarkerPresenceAtCleanup = mutableListOf<Boolean>()
        var beforeSelectedArchiveCleanupAction: ((File) -> Unit)? = null
        var failCommittedJournalDirectoryDeleteCount = 0
        var failCommittedMarkerRepublishBeforeRenameOnce = false
        var beforeCommittedMarkerRepublishAction: (() -> Unit)? = null
        var prepareRollbackCalls = 0
        var pauseCount = 0
        var failPauseForRestoreCount = 0
        var pauseFailure: IOException? = null
        var beforePauseForRestoreAction: (() -> Unit)? = null
        var failPlaintextSnapshotDirectorySyncOnce = false
        var armPlaintextSnapshotDirectorySyncBeforeRollbackCleanup = false
        var plaintextSnapshotAbsentAtParentDirectorySyncFailure = false
        var failJournalDirectorySyncAfterSnapshotCleanupCount = 0
        var armJournalDirectorySyncFailureAfterSnapshotCleanup = false
        var journalDirectorySyncFailureArmed = false
        var journalDirectorySyncCalls = 0
        var noBackupDirectorySyncCalls = 0
        var failNoBackupParentSyncOnce = false
        var failNoBackupParentSyncOnCall = 0
        var plaintextSnapshotCleanupParentSyncCalls = 0
        var plaintextSnapshotDirectorySyncCalls = 0
        var plaintextSnapshotDirectorySyncCompletedCalls = 0
        val directorySyncTrace = mutableListOf<String>()
        val restoredPreferencesFileSyncTrace = mutableListOf<String>()
        val cleanupMarkerPresenceAtNoBackupDirectorySync = mutableListOf<Boolean>()
        override suspend fun <T> withPaused(block: () -> T): T {
            pauseCount++
            return block()
        }
        val pauseContexts = mutableListOf<Context>()
        override fun pauseForRestore(context: Context) {
            pauseContexts += context
            val action = beforePauseForRestoreAction
            beforePauseForRestoreAction = null
            action?.invoke()
            if (failPauseForRestoreCount > 0) {
                failPauseForRestoreCount--
                // The rollback path removes the plaintext snapshot before its next pause hook.
                // Arm the parent-fsync failure on the first restore pause failure so it is active
                // during rollback cleanup, rather than arming it after cleanup has already run.
                if (failPauseForRestoreCount == 1 && armPlaintextSnapshotDirectorySyncBeforeRollbackCleanup) {
                    armPlaintextSnapshotDirectorySyncBeforeRollbackCleanup = false
                    failPlaintextSnapshotDirectorySyncOnce = true
                }
                throw pauseFailure ?: IOException("injected pause failure after restore")
            }
        }
        override fun beforeCommittedJournalCleanup() {
            committedMarkerPresenceAtCleanup += File(
                context.noBackupFilesDir, "glafira-restore-journal/restore.committed"
            ).isFile
            val action = beforeCommittedCleanupAction
            beforeCommittedCleanupAction = null
            action?.invoke()
            if (failCommittedCleanupOnce || failCommittedCleanupCount > 0) {
                failCommittedCleanupOnce = false
                if (failCommittedCleanupCount > 0) failCommittedCleanupCount--
                throw IOException("injected interruption before committed journal cleanup")
            }
        }
        override fun beforeRollbackPreparation() { prepareRollbackCalls++ }
        override fun beforeCommittedMarkerRepublishRename() {
            val action = beforeCommittedMarkerRepublishAction
            beforeCommittedMarkerRepublishAction = null
            action?.invoke()
            if (failCommittedMarkerRepublishBeforeRenameOnce) {
                failCommittedMarkerRepublishBeforeRenameOnce = false
                throw IOException("injected committed marker republish failure before rename")
            }
        }
        override fun beforeCommittedJournalDirectoryDelete() {
            if (failCommittedJournalDirectoryDeleteCount > 0) {
                failCommittedJournalDirectoryDeleteCount--
                throw IOException("injected committed journal directory deletion failure")
            }
        }
        override fun beforeSelectedArchiveCleanup(selectedArchive: File) {
            val action = beforeSelectedArchiveCleanupAction
            beforeSelectedArchiveCleanupAction = null
            action?.invoke(selectedArchive)
        }
        override fun beforeRestoredPreferencesFileSync(file: File) {
            restoredPreferencesFileSyncTrace += file.canonicalPath
        }
        override fun beforeDirectorySync(directory: File) {
            val journalDirectory = File(context.noBackupFilesDir, "glafira-restore-journal").absoluteFile
            directorySyncTrace += when {
                directory.canonicalFile == context.filesDir.canonicalFile -> "filesDir"
                directory.canonicalFile == File(context.filesDir, ".glafira-core-snapshot").canonicalFile -> "snapshotDir"
                directory.canonicalFile == journalDirectory.canonicalFile -> "journalDir"
                directory.canonicalFile == context.noBackupFilesDir.canonicalFile -> "noBackupDir"
                directory.canonicalFile == File(context.applicationInfo.dataDir, "shared_prefs").canonicalFile -> "sharedPrefsFixture"
                else -> "other:${directory.name}"
            }
            if (directory.canonicalFile == context.noBackupFilesDir.canonicalFile) {
                noBackupDirectorySyncCalls++
                cleanupMarkerPresenceAtNoBackupDirectorySync += File(
                    context.noBackupFilesDir, ".glafira-restore-cleanup.pending"
                ).isFile
                if (failNoBackupParentSyncOnce) {
                    failNoBackupParentSyncOnce = false
                    throw IOException("injected noBackupFilesDir fsync failure")
                }
                if (failNoBackupParentSyncOnCall > 0 &&
                    noBackupDirectorySyncCalls == failNoBackupParentSyncOnCall
                ) {
                    failNoBackupParentSyncOnCall = 0
                    throw IOException("injected noBackupFilesDir fsync failure after journal deletion")
                }
            }
            if (directory.canonicalFile == journalDirectory.canonicalFile) {
                journalDirectorySyncCalls++
                if (journalDirectorySyncFailureArmed && failJournalDirectorySyncAfterSnapshotCleanupCount > 0) {
                    failJournalDirectorySyncAfterSnapshotCleanupCount--
                    throw IOException("injected journal fsync failure after portable snapshot cleanup")
                }
            }
            if (directory.canonicalFile == context.filesDir.canonicalFile) {
                plaintextSnapshotDirectorySyncCalls++
                if (armJournalDirectorySyncFailureAfterSnapshotCleanup &&
                    plaintextSnapshotDirectorySyncCalls >= 2 &&
                    !File(context.filesDir, ".glafira-core-snapshot").exists()
                ) {
                    armJournalDirectorySyncFailureAfterSnapshotCleanup = false
                    journalDirectorySyncFailureArmed = true
                    plaintextSnapshotCleanupParentSyncCalls++
                }
                if (failPlaintextSnapshotDirectorySyncOnce) {
                    plaintextSnapshotAbsentAtParentDirectorySyncFailure =
                        !File(context.filesDir, ".glafira-core-snapshot").exists()
                    failPlaintextSnapshotDirectorySyncOnce = false
                    throw IOException("injected plaintext snapshot parent-directory fsync failure")
                }
            }
        }
        override fun afterDirectorySync(directory: File) {
            if (directory.absoluteFile == context.filesDir.absoluteFile) {
                plaintextSnapshotDirectorySyncCompletedCalls++
            }
        }
    }
    private val fixtureRuntimeHooks = FixtureBackupRuntimeHooks()

    @Before
    fun setUp() = runBlocking {
        acquireFixtureLifetimeLock()
        try {
            // Keep the lifetime lock from before orphan reclamation through teardown so
            // another test setup cannot reclaim a fixture that is still in use.
            cleanupOwnedLeftoverRollbackFixture()
            registeredFixtureKeyAlias = false
            testRunId = UUID.randomUUID().toString()
            fixtureRuntimeHooks.pauseContexts.clear()
            fixtureRuntimeHooks.pauseCount = 0
            fixtureRuntimeHooks.failPauseForRestoreCount = 0
            fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce = false
            fixtureRuntimeHooks.armJournalDirectorySyncFailureAfterSnapshotCleanup = false
            fixtureRuntimeHooks.journalDirectorySyncFailureArmed = false
            fixtureRuntimeHooks.plaintextSnapshotCleanupParentSyncCalls = 0
            val aliasSuffix = testRunId.replace("-", "")
            rollbackCipher = GlafiraRollbackSnapshotCipher("glafira_test_rollback_$aliasSuffix")
            check(rollbackCipher.keyAlias != GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS)
            fixtureStagingRoot = File(appContext.cacheDir, ".glafira-backup-test-staging-$testRunId")
            check(fixtureStagingRoot.mkdir()) { "Could not exclusively create backup fixture staging root." }
            createdFixtureStagingRoot = true
            writeFixtureRootOwnerMarker(testRunId, fixtureStagingRoot, rollbackCipher.keyAlias)
            testRoot = File(appContext.cacheDir, "glafira-backup-test-$testRunId")
            publishFixtureDirectory(fixtureStagingRoot, testRoot)
            createdFixtureStagingRoot = false
            createdFixtureRoot = true
            syncMarkerDirectory(appContext.cacheDir)
            context = IsolatedBackupTestContext(appContext, testRoot)
            registerFixtureKeyAlias(rollbackCipher.keyAlias, testRunId)
            store = GlafiraTaskStore(context)
            assertEquals(File(testRoot, "databases/glafira_core_tasks.db").absolutePath, store.writableDatabase.path)
            ownsFixture = true
        } catch (error: Throwable) {
            // Once a fixture is claimed, @After owns lock release and cleanup even if
            // store construction fails. Before ownership publication, only remove the
            // directory this setup just created exclusively; never infer ownership later.
            if (!ownsFixture) {
                try {
                    if (createdFixtureStagingRoot && ::fixtureStagingRoot.isInitialized) {
                        cleanupUnclaimedFixtureRoot(fixtureStagingRoot, true, if (::testRunId.isInitialized) testRunId else null)
                    }
                    cleanupUnclaimedFixtureRoot(
                        root = if (::testRoot.isInitialized) testRoot else null,
                        createdByThisSetup = createdFixtureRoot,
                        runId = if (::testRunId.isInitialized) testRunId else null
                    )
                } catch (cleanup: Throwable) {
                    error.addSuppressed(cleanup)
                } finally {
                    releaseFixtureLifetimeLock()
                }
            }
            throw error
        }
    }
    @After
    fun tearDown(): Unit = runBlocking<Unit> {
        try {
            if (!ownsFixture) return@runBlocking
            var failure: Throwable? = null
            try {
                if (::store.isInitialized) store.close()
            } catch (error: Throwable) {
                failure = error
            }
            try {
                // Some tests deliberately leave rollback evidence behind to prove that
                // interrupted recovery remains recoverable. Teardown must preserve that
                // fixture without converting the expected preservation into a test failure.
                val safeToDelete = runCatching {
                    if (!::testRoot.isInitialized) return@runCatching false
                    val rootPath = testRoot.toPath()
                    if (Files.isSymbolicLink(rootPath) ||
                        !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)
                    ) return@runCatching false
                    val noBackupDirectory = File(testRoot, "no-backup")
                    val installationMarker = rollbackOwnerMarker()
                    val fixtureJournal = File(noBackupDirectory, "glafira-restore-journal")
                    // Inspect every component without following links. readAttributes with
                    // NOFOLLOW_LINKS sees dangling symlinks as existing link objects; a
                    // missing child is safe, but a link or unexpected file type is not.
                    fun isAbsentOrExpectedType(path: Path, expectedDirectory: Boolean): Boolean =
                        try {
                            val attributes = Files.readAttributes(
                                path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
                            )
                            !attributes.isSymbolicLink &&
                                if (expectedDirectory) attributes.isDirectory else attributes.isRegularFile
                        } catch (_: java.nio.file.NoSuchFileException) {
                            true
                        }
                    if (!isAbsentOrExpectedType(noBackupDirectory.toPath(), expectedDirectory = true) ||
                        !isAbsentOrExpectedType(installationMarker.toPath(), expectedDirectory = false) ||
                        !isAbsentOrExpectedType(fixtureJournal.toPath(), expectedDirectory = true)
                    ) return@runCatching false
                    val ownerMarkerExists = existsNoFollowOrFail(installationMarker.toPath())
                    val journalExists = existsNoFollowOrFail(fixtureJournal.toPath())
                    if (ownerMarkerExists || journalExists) return@runCatching false
                    checkFixtureRootOwnership(testRunId, testRoot)
                    val aliasOwner = fixtureKeyOwnerMarker(rollbackCipher.keyAlias, testRunId)
                    registeredFixtureKeyAlias && aliasOwner.isFile &&
                        !Files.isSymbolicLink(aliasOwner.toPath()) &&
                        aliasOwner.readText(Charsets.UTF_8) == rollbackCipher.keyAlias
                }.getOrDefault(false)
                if (safeToDelete) {
                    rollbackCipher.deleteKey()
                    deleteTreeWithoutFollowingLinks(testRoot.toPath())
                    syncMarkerDirectory(checkNotNull(testRoot.parentFile))
                    clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, testRunId)
                    registeredFixtureKeyAlias = false
                }
            } catch (cleanup: Throwable) {
                if (failure != null) failure!!.addSuppressed(cleanup) else failure = cleanup
            }
            if (failure != null) throw failure!!
        } finally {
            releaseFixtureLifetimeLock()
        }
    }
    private fun acquireFixtureLifetimeLock() {
        FIXTURE_LIFETIME_PROCESS_LOCK.lock()
        try {
            val lockFile = File(appContext.noBackupFilesDir, "glafira-backup-fixture-lifetime.lock")
            fixtureLifetimeFile = RandomAccessFile(lockFile, "rw")
            fixtureLifetimeFileLock = fixtureLifetimeFile!!.channel.lock()
            check(fixtureLifetimeFileLock!!.isValid) { "Could not hold backup fixture lifetime lock." }
        } catch (error: Throwable) {
            try {
                fixtureLifetimeFile?.close()
            } finally {
                fixtureLifetimeFile = null
                FIXTURE_LIFETIME_PROCESS_LOCK.unlock()
            }
            throw error
        }
    }

    private fun releaseFixtureLifetimeLock() {
        try {
            fixtureLifetimeFileLock?.release()
        } finally {
            fixtureLifetimeFileLock = null
            try {
                fixtureLifetimeFile?.close()
            } finally {
                fixtureLifetimeFile = null
                if (FIXTURE_LIFETIME_PROCESS_LOCK.isHeldByCurrentThread) {
                    FIXTURE_LIFETIME_PROCESS_LOCK.unlock()
                }
            }
        }
    }

    private fun isolatedCoordinator() =
        GlafiraCoreBackupCoordinator(context, store, rollbackCipher, fixtureRuntimeHooks)

    /**
     * Production restore pauses the real Core scheduler. This fixture injects a recorder/no-op
     * runtime hook and must not cancel app-owned work. Skip while any known unique Core queue
     * work is unfinished so the isolated fixture cannot race the application's active work.
     */
    private fun assertNoActiveCoreWork() {
        val workManager = androidx.work.WorkManager.getInstance(appContext)
        listOf("glafira-core-queue-drain", "glafira-core-queue-retry", "glafira-core-queue-network")
            .forEach { uniqueName ->
                val active = workManager.getWorkInfosForUniqueWork(uniqueName).get()
                    .filterNot { it.state.isFinished }
                org.junit.Assume.assumeTrue(
                    "Skip isolated backup test while app-owned Core work is active: $uniqueName",
                    active.isEmpty()
                )
            }
    }

    private class IsolatedBackupTestContext(base: Context, private val root: File) : ContextWrapper(base) {
        private val databases = File(root, "databases").apply { mkdirs() }
        private val files = File(root, "files").apply { mkdirs() }; private val noBackup = File(root, "no-backup").apply { mkdirs() }; private val cache = File(root, "cache").apply { mkdirs() }
        private val sharedPreferences = File(root, "shared_prefs").apply { mkdirs() }
        private val isolatedApplicationInfo = android.content.pm.ApplicationInfo(base.applicationInfo).apply {
            dataDir = root.absolutePath
        }
        init {
            File(sharedPreferences, "glafira_prefs.xml").let { if (!it.exists()) it.writeText("<map/>") }
        }
        override fun getApplicationInfo(): android.content.pm.ApplicationInfo = isolatedApplicationInfo
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(databases, name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, errorHandler: android.database.DatabaseErrorHandler?) =
            android.database.sqlite.SQLiteDatabase.openDatabase(
                getDatabasePath(name).absolutePath, factory, android.database.sqlite.SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler
            )
        override fun deleteDatabase(name: String): Boolean = getDatabasePath(name).delete()
        override fun databaseList(): Array<String> = databases.list() ?: emptyArray()
        override fun getFilesDir(): File = files; override fun getNoBackupFilesDir(): File = noBackup; override fun getCacheDir(): File = cache
        private val preferences = java.util.concurrent.ConcurrentHashMap<String, SharedPreferences>()
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            preferences.computeIfAbsent(name) { InMemoryBackupPreferences() }
    }

    private class InMemoryBackupPreferences : SharedPreferences {
        private val values = linkedMapOf<String, Any>()
        override fun getAll(): MutableMap<String, *> = synchronized(values) { values.toMutableMap() }
        override fun getString(key: String, defValue: String?): String? = synchronized(values) { values[key] as? String ?: defValue }
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
            synchronized(values) { (values[key] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: defValues?.toSet() }
        override fun getInt(key: String, defValue: Int): Int = synchronized(values) { values[key] as? Int ?: defValue }
        override fun getLong(key: String, defValue: Long): Long = synchronized(values) { values[key] as? Long ?: defValue }
        override fun getFloat(key: String, defValue: Float): Float = synchronized(values) { values[key] as? Float ?: defValue }
        override fun getBoolean(key: String, defValue: Boolean): Boolean = synchronized(values) { values[key] as? Boolean ?: defValue }
        override fun contains(key: String): Boolean = synchronized(values) { values.containsKey(key) }
        override fun edit(): SharedPreferences.Editor = MemoryEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        private inner class MemoryEditor : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private var clearAll = false
            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor = apply { updates[key] = values?.toSet() }
            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { updates[key] = value }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { updates[key] = value }
            override fun remove(key: String): SharedPreferences.Editor = apply { updates[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                synchronized(values) {
                    if (clearAll) values.clear()
                    updates.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
                }
                return true
            }
            override fun apply() { commit() }
        }
    }
    private suspend fun <T> withFixtureLocks(block: () -> T): T = withTimeout(MAINTENANCE_TIMEOUT_MILLIS) {
        GlafiraCoreMaintenanceGate.withExclusive {
            block()
        }
    }
    /**
     * Read persisted enablement without constructing GlafiraCoreRuntimeOwner: its constructor
     * migrates preferences and creates/updates installation databases, which this fixture does not own.
     */
    private fun appCoreRuntimeEnabledWithoutInitialization(): Boolean {
        val database = appContext.getDatabasePath("glafira_core_runtime_config.db")
        if (database.isFile) {
            try {
                val enabled = android.database.sqlite.SQLiteDatabase.openDatabase(
                    database.absolutePath,
                    null,
                    android.database.sqlite.SQLiteDatabase.OPEN_READONLY
                ).use { db ->
                    db.rawQuery(
                        "SELECT config_version, enabled FROM runtime_config WHERE singleton_id = 1",
                        null
                    ).use { cursor ->
                        if (!cursor.moveToFirst()) null
                        else if (cursor.getInt(0) != 1) true
                        else cursor.getInt(1) == 1
                    }
                }
                if (enabled != null) return enabled
            } catch (_: Exception) {
                return true // Unknown persistent state is treated as enabled; setup must skip.
            }
        }
        val legacyPreferencesFile = File(
            appContext.applicationInfo.dataDir,
            "shared_prefs/glafira_core_runtime.xml"
        )
        if (!legacyPreferencesFile.isFile) return false
        return appContext.getSharedPreferences("glafira_core_runtime", Context.MODE_PRIVATE)
            .getBoolean("runtime_enabled", false)
    }

    private fun existsNoFollowOrFail(path: Path): Boolean = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        true
    } catch (_: java.nio.file.NoSuchFileException) {
        false
    }

    private fun rollbackOwnerMarker(runId: String = testRunId): File {
        val name = if (runId == testRunId) "glafira-backup-instrumentation-owner"
            else "glafira-backup-instrumentation-owner-$runId"
        return File(context.noBackupFilesDir, name)
    }

    private fun hasAppOwnedRollbackArtifactsReadOnly(): Boolean {
        val journal = File(appContext.noBackupFilesDir, "glafira-restore-journal")
        if (journal.exists()) return true
        return appContext.cacheDir.listFiles { file ->
            file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
        }.orEmpty().any { it.exists() }
    }


    private fun syncMarkerDirectory(directory: File) {
        val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    private fun writeRollbackOwnerMarker(
        runId: String,
        beforePublish: () -> Unit = {},
        afterPartialWrite: () -> Unit = {},
        beforeDirectorySync: () -> Unit = {}
    ) {
        val marker = rollbackOwnerMarker(runId)
        val parent = checkNotNull(marker.parentFile)
        check(!existsNoFollowOrFail(marker.toPath())) {
            "A previous test-owned rollback operation must be recovered first."
        }
        val temporary = File(parent, ".${marker.name}.${UUID.randomUUID()}.tmp")
        try {
            beforePublish()
            FileChannel.open(
                temporary.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS
            ).use { channel ->
                val buffer = ByteBuffer.wrap(runId.toByteArray(Charsets.UTF_8))
                val originalLimit = buffer.limit()
                buffer.limit(buffer.position() + maxOf(1, buffer.remaining() / 2))
                while (buffer.hasRemaining()) channel.write(buffer)
                buffer.limit(originalLimit)
                afterPartialWrite()
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            // Publish only complete, synced ownership evidence. If the parent fsync fails,
            // keep the published marker so later recovery can still identify the owner.
            Files.move(temporary.toPath(), marker.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            beforeDirectorySync()
            syncMarkerDirectory(parent)
        } catch (error: Throwable) {
            try {
                Files.deleteIfExists(temporary.toPath())
            } catch (cleanup: Throwable) {
                if (cleanup !== error) error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    private fun clearRollbackOwnerMarker(runId: String) {
        val marker = rollbackOwnerMarker(runId)
        if (marker.exists()) {
            check(marker.readText(Charsets.UTF_8) == runId) { "Refusing to clear another rollback generation." }
            check(marker.delete()) { "Could not clear test rollback owner marker." }
            syncMarkerDirectory(checkNotNull(marker.parentFile))
        }
    }

    private fun cleanupUnclaimedFixtureRoot(root: File?, createdByThisSetup: Boolean, runId: String?) {
        // The caller must prove it won the exclusive mkdir or staging-directory creation.
        // A fixture-looking path or absent marker is never ownership evidence.
        if (!createdByThisSetup || root == null || runId == null) return
        check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        deleteTreeWithoutFollowingLinks(root.toPath())
        // Do not delete a Keystore key from the unclaimed-setup cleanup path. Even when
        // this setup published an alias marker, a failed/ambiguous run-ID claim must leave
        // key reclamation to cleanupOwnedLeftoverRollbackFixture(), which rechecks the
        // durable marker, exact alias, root owner record and absence of recovery evidence
        // while holding the cross-process fixture lifetime lock.
        syncMarkerDirectory(appContext.cacheDir)
    }

    private fun fixtureRootOwnerMarker(root: File): File = File(root, "fixture.owner")

    private fun writeFixtureRootOwnerMarker(runId: String, root: File, alias: String) {
        val marker = fixtureRootOwnerMarker(root)
        val temporary = File(root, ".fixture.owner.$runId.tmp")
        check(!existsNoFollowOrFail(marker.toPath())) { "Fixture root ownership marker already exists." }
        check(!existsNoFollowOrFail(temporary.toPath())) { "Fixture root ownership temp already exists." }
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write("$runId\n$alias".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            try {
                Files.move(temporary.toPath(), marker.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), marker.toPath())
            }
            // Once published, retain the ownership record even if this directory fsync fails.
            syncMarkerDirectory(root)
        } catch (error: Throwable) {
            try {
                Files.deleteIfExists(temporary.toPath())
            } catch (cleanup: Throwable) {
                if (cleanup !== error) error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    private fun publishFixtureDirectory(stagingRoot: File, targetRoot: File) {
        check(!existsNoFollowOrFail(targetRoot.toPath()) && !Files.isSymbolicLink(targetRoot.toPath())) {
            "Refusing to replace an existing backup fixture root."
        }
        check(stagingRoot.renameTo(targetRoot)) {
            "Could not atomically publish the owned backup fixture directory."
        }
    }

    private fun checkFixtureRootOwnership(runId: String, root: File) {
        val marker = fixtureRootOwnerMarker(root)
        val expectedAlias = "glafira_test_rollback_" + runId.replace("-", "")
        check(marker.isFile && !Files.isSymbolicLink(marker.toPath()) &&
            marker.readText(Charsets.UTF_8) == "$runId\n$expectedAlias"
        ) {
            "Refusing to reclaim a fixture root without its pre-published ownership record."
        }
        check(root.parentFile?.canonicalFile == appContext.cacheDir.canonicalFile) {
            "Fixture root escaped the application cache directory."
        }
        check(root.name == "glafira-backup-test-$runId") {
            "Fixture root name does not match its canonical run UUID."
        }
    }

    private fun deleteTreeWithoutFollowingLinks(root: Path) {
        check(!Files.isSymbolicLink(root)) { "Refusing to recursively delete a symbolic-link fixture root." }
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun fixtureKeyOwnerMarker(alias: String, runId: String): File {
        val expected = "glafira_test_rollback_" + runId.replace("-", "")
        val kind = when (alias) {
            expected -> "primary"
            expected + "_second" -> "second"
            expected + "_third" -> "third"
            else -> error("Alias is not owned by this fixture run.")
        }
        return File(appContext.noBackupFilesDir, "glafira-test-key-owner-$runId-$kind")
    }

    private fun registerFixtureKeyAlias(alias: String, runId: String) {
        val expected = "glafira_test_rollback_" + runId.replace("-", "")
        require(alias == expected || alias == expected + "_second" || alias == expected + "_third") {
            "Only this run's uniquely scoped fixture aliases may be registered."
        }
        // Never claim a pre-existing Keystore alias: the owner marker would otherwise
        // authorize cleanup of a key this fixture did not create.
        check(!GlafiraRollbackSnapshotCipher(alias).keyExists()) {
            "Refusing to register a fixture alias that already exists in Keystore."
        }
        val marker = fixtureKeyOwnerMarker(alias, runId)
        check(!existsNoFollowOrFail(marker.toPath())) { "Fixture key ownership marker already exists." }
        val temporary = File(
            checkNotNull(marker.parentFile),
            ".${marker.name}.${UUID.randomUUID()}.tmp"
        )
        try {
            FileOutputStream(temporary, false).use {
                it.write(alias.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(temporary.renameTo(marker)) { "Could not atomically publish fixture key ownership." }
            registeredFixtureKeyAlias = true
            // If this fsync fails, retain the complete published marker: the alias is unique
            // to this run and a later setup can safely reclaim it, even after process death.
            syncMarkerDirectory(checkNotNull(marker.parentFile))
        } catch (error: Throwable) {
            if (temporary.exists()) temporary.delete()
            throw error
        }
    }

    private fun clearFixtureKeyAliasOwner(alias: String, runId: String) {
        val marker = fixtureKeyOwnerMarker(alias, runId)
        if (marker.exists()) {
            check(marker.readText(Charsets.UTF_8) == alias) {
                "Refusing to clear a fixture-key owner marker for another alias."
            }
            check(marker.delete()) { "Could not remove fixture-key owner marker." }
            syncMarkerDirectory(checkNotNull(marker.parentFile))
        }
    }

    // Reclaim only aliases whose durable owner marker proves this test created them.
    // If a matching fixture journal remains, preserve its key and recovery evidence.
    private fun cleanupOwnedLeftoverRollbackFixture() {
        check(fixtureLifetimeFileLock?.isValid == true) {
            "Orphan fixture reclamation requires the lifetime lock held from setup through teardown."
        }
        val ownerDirectory = appContext.noBackupFilesDir
        val temporaryMarkerPattern = Regex(
            """\.glafira-test-key-owner-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-(primary|second|third)\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.tmp"""
        )
        val abandonedTemporaryMarkers = ownerDirectory.listFiles { file ->
            temporaryMarkerPattern.matches(file.name) &&
                Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        }.orEmpty()
        abandonedTemporaryMarkers.forEach { temporary ->
            check(!temporary.exists() || temporary.delete()) {
                "Could not reclaim interrupted fixture alias registration."
            }
        }
        if (abandonedTemporaryMarkers.isNotEmpty()) syncMarkerDirectory(ownerDirectory)
        ownerDirectory.listFiles { file ->
            file.name.startsWith("glafira-test-key-owner-")
        }.orEmpty().sortedBy { if (it.name.endsWith("-primary")) 1 else 0 }.forEach { marker ->
            if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) return@forEach
            val markerName = marker.name.removePrefix("glafira-test-key-owner-")
            val kind = when {
                markerName.endsWith("-second") -> "second"
                markerName.endsWith("-third") -> "third"
                markerName.endsWith("-primary") -> "primary"
                else -> return@forEach
            }
            val runId = markerName.removeSuffix("-" + kind)
            val parsed = try { UUID.fromString(runId) } catch (_: IllegalArgumentException) { null }
            if (parsed == null || parsed.toString() != runId) return@forEach
            val expected = "glafira_test_rollback_" + runId.replace("-", "")
            val alias = marker.readText(Charsets.UTF_8)
            val expectedAlias = when (kind) {
                "second" -> expected + "_second"
                "third" -> expected + "_third"
                else -> expected
            }
            if (alias != expectedAlias) return@forEach
            // The lifetime lock protects the scan from other test processes, but this
            // process's current fixture is still live and must never be reclaimed.
            if (::testRunId.isInitialized && runId == testRunId) return@forEach
            val root = File(appContext.cacheDir, "glafira-backup-test-$runId")
            if (Files.isSymbolicLink(root.toPath())) return@forEach
            if (root.exists()) {
                if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return@forEach
                val rootOwner = fixtureRootOwnerMarker(root)
                if (!rootOwner.isFile || Files.isSymbolicLink(rootOwner.toPath()) ||
                    rootOwner.readText(Charsets.UTF_8) != "$runId\n$expected"
                ) return@forEach
            }
            val noBackupDirectory = File(root, "no-backup")
            val journal = File(noBackupDirectory, "glafira-restore-journal")
            val recoveryOwner = File(noBackupDirectory, "glafira-backup-instrumentation-owner")
            if (Files.isSymbolicLink(noBackupDirectory.toPath()) ||
                (existsNoFollowOrFail(noBackupDirectory.toPath()) &&
                    !Files.isDirectory(noBackupDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)) ||
                Files.isSymbolicLink(journal.toPath()) ||
                Files.isSymbolicLink(recoveryOwner.toPath())
            ) return@forEach
            if (existsNoFollowOrFail(journal.toPath()) || existsNoFollowOrFail(recoveryOwner.toPath())) return@forEach
            GlafiraRollbackSnapshotCipher(alias).deleteKey()
            if (root.exists()) {
                deleteTreeWithoutFollowingLinks(root.toPath())
                syncMarkerDirectory(appContext.cacheDir)
            }
            check(marker.delete()) { "Could not remove stale fixture-key owner marker." }
            syncMarkerDirectory(ownerDirectory)
        }
        // Reclaim staging/final fixture roots whose process died before publishing the
        // separate Keystore-alias marker. Their owner record was fsynced before atomic rename.
        val orphanRoots = appContext.cacheDir.listFiles { file ->
            file.name.startsWith(".glafira-backup-test-staging-") ||
                file.name.startsWith("glafira-backup-test-")
        }.orEmpty()
        orphanRoots.forEach { root ->
            if (Files.isSymbolicLink(root.toPath()) ||
                !Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return@forEach
            val prefix = if (root.name.startsWith(".glafira-backup-test-staging-"))
                ".glafira-backup-test-staging-" else "glafira-backup-test-"
            val runId = root.name.removePrefix(prefix)
            val parsed = try { UUID.fromString(runId) } catch (_: IllegalArgumentException) { null }
            if (parsed == null || parsed.toString() != runId) return@forEach
            if (::testRunId.isInitialized && runId == testRunId) return@forEach
            val owner = fixtureRootOwnerMarker(root)
            val alias = "glafira_test_rollback_" + runId.replace("-", "")
            if (!owner.isFile || Files.isSymbolicLink(owner.toPath()) ||
                owner.readText(Charsets.UTF_8) != "$runId\n$alias"
            ) return@forEach
            val noBackupDirectory = File(root, "no-backup")
            val journal = File(noBackupDirectory, "glafira-restore-journal")
            val recoveryOwner = File(noBackupDirectory, "glafira-backup-instrumentation-owner")
            if (Files.isSymbolicLink(noBackupDirectory.toPath()) ||
                (existsNoFollowOrFail(noBackupDirectory.toPath()) &&
                    !Files.isDirectory(noBackupDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)) ||
                Files.isSymbolicLink(journal.toPath()) ||
                Files.isSymbolicLink(recoveryOwner.toPath())
            ) return@forEach
            if (existsNoFollowOrFail(journal.toPath()) || existsNoFollowOrFail(recoveryOwner.toPath())) return@forEach
            // The root marker proves directory ownership, not Keystore alias ownership.
            // If the process died before publishing the independent key-owner marker,
            // preserve the alias rather than guessing from the UUID-derived name.
            deleteTreeWithoutFollowingLinks(root.toPath())
            syncMarkerDirectory(appContext.cacheDir)
        }
    }

    @Test
    fun suffixOwnerMarkerVisitedBeforePrimaryStillReclaimsBothKeysAndRoot() {
        val runId = UUID.randomUUID().toString()
        val primaryAlias = "glafira_test_rollback_" + runId.replace("-", "")
        val suffixAlias = primaryAlias + "_second"
        val root = File(appContext.cacheDir, "glafira-backup-test-$runId")
        val noBackup = File(root, "no-backup")
        val ownerDirectory = appContext.noBackupFilesDir
        val suffixMarker = File(ownerDirectory, "glafira-test-key-owner-$runId-second")
        val primaryMarker = File(ownerDirectory, "glafira-test-key-owner-$runId-primary")
        assertTrue(root.mkdir())
        assertTrue(noBackup.mkdir())
        writeFixtureRootOwnerMarker(runId, root, primaryAlias)
        // Publish the suffixed record first; the sweep must still validate the root
        // against the primary alias and must not strand the primary marker afterward.
        suffixMarker.writeText(suffixAlias)
        primaryMarker.writeText(primaryAlias)
        try {
            cleanupOwnedLeftoverRollbackFixture()
            assertFalse("The owned orphan fixture root must be reclaimed", root.exists())
            assertFalse("The suffixed alias marker must be reclaimed", suffixMarker.exists())
            assertFalse("The primary alias marker must be reclaimed", primaryMarker.exists())
        } finally {
            if (root.exists()) deleteTreeWithoutFollowingLinks(root.toPath())
            suffixMarker.delete()
            primaryMarker.delete()
        }
    }

    @Test
    fun orphanFixtureWithNonDirectoryNoBackupEntryIsSkippedWithoutAbortingSweep() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val root = File(appContext.cacheDir, "glafira-backup-test-$runId")
        val noBackup = File(root, "no-backup")
        val ownerMarker = File(appContext.noBackupFilesDir, "glafira-test-key-owner-$runId-primary")
        assertTrue(root.mkdir())
        writeFixtureRootOwnerMarker(runId, root, alias)
        noBackup.writeText("not a directory")
        ownerMarker.writeText(alias)
        try {
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("A malformed no-backup entry must not be treated as an absent child directory", noBackup.isFile)
            assertTrue("The orphan root must be preserved when its recovery subtree is malformed", root.isDirectory)
            assertTrue("The key-owner record must remain available for a later safe sweep", ownerMarker.isFile)
        } finally {
            if (root.exists()) deleteTreeWithoutFollowingLinks(root.toPath())
            ownerMarker.delete()
        }
    }

    @Test
    fun finalDirectoryCollisionPreservesPreexistingRootAndCleansOnlyStaging() {
        val runId = UUID.randomUUID().toString()
        val staging = File(appContext.cacheDir, ".glafira-backup-test-staging-$runId")
        val existing = File(appContext.cacheDir, "glafira-backup-test-$runId")
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        assertTrue(staging.mkdir())
        writeFixtureRootOwnerMarker(runId, staging, alias)
        assertTrue(existing.mkdir())
        val canary = File(existing, "unowned.txt").apply { writeText("must-survive") }
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                publishFixtureDirectory(staging, existing)
            }
            assertTrue(
                "The shared publication path must report the final-directory collision",
                failure.message.orEmpty().contains("existing backup fixture root")
            )
            assertTrue("The pre-existing final directory must remain untouched", canary.isFile)
            cleanupUnclaimedFixtureRoot(staging, createdByThisSetup = true, runId = runId)
            assertFalse("Only the staging directory created by this setup is removed", staging.exists())
            assertTrue("The pre-existing final directory must survive cleanup", canary.isFile)
        } finally {
            if (staging.exists()) deleteTreeWithoutFollowingLinks(staging.toPath())
            if (existing.exists()) deleteTreeWithoutFollowingLinks(existing.toPath())
        }
    }


    @Test
    fun nonFileKeyOwnerRecordsArePreservedWithoutBlockingCleanup() {
        val runId = UUID.randomUUID().toString()
        val directoryMarker = File(appContext.noBackupFilesDir, "glafira-test-key-owner-" + runId + "-primary")
        assertTrue(directoryMarker.mkdir())
        val temporaryDirectory = File(appContext.noBackupFilesDir, ".glafira-test-key-owner-" + runId + "-primary." + UUID.randomUUID() + ".tmp")
        assertTrue(temporaryDirectory.mkdir())
        try {
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("Directory masquerading as a key-owner marker is preserved", directoryMarker.isDirectory)
            assertTrue("Directory masquerading as a temporary marker is preserved", temporaryDirectory.isDirectory)
        } finally {
            directoryMarker.delete()
            temporaryDirectory.delete()
        }
    }

    @Test
    fun orphanCleanupPreservesSymlinkRootsAndTheirTargets() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val marker = File(appContext.noBackupFilesDir, "glafira-test-key-owner-" + runId + "-primary")
        FileOutputStream(marker).use { output ->
            output.write(alias.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        val target = File(appContext.cacheDir, "unrelated-target-" + runId).apply {
            mkdir()
            File(this, "keep.txt").writeText("must-survive")
        }
        val root = File(appContext.cacheDir, "glafira-backup-test-" + runId)
        try {
            Os.symlink(target.absolutePath, root.absolutePath)
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("Symlink target remains untouched", File(target, "keep.txt").isFile)
            assertTrue("Symlink root is preserved", Files.isSymbolicLink(root.toPath()))
            assertTrue("Alias owner marker is preserved for manual recovery", marker.exists())
        } finally {
            if (Files.isSymbolicLink(root.toPath())) Os.remove(root.absolutePath)
            target.deleteRecursively()
            marker.delete()
        }
    }

    @Test
    fun orphanedTemporaryAliasRegistrationIsReclaimedOnlyForCanonicalOwnedNames() {
        val validRun = UUID.randomUUID().toString()
        val validTemp = File(appContext.noBackupFilesDir, ".glafira-test-key-owner-" + validRun + "-primary." + UUID.randomUUID() + ".tmp").apply { writeText("partial-registration") }
        val malformed = listOf(
            File(appContext.noBackupFilesDir, ".glafira-test-key-owner-abandoned-" + UUID.randomUUID() + ".tmp"),
            File(appContext.noBackupFilesDir, ".glafira-test-key-owner-" + validRun + "-unknown." + UUID.randomUUID() + ".tmp"),
            File(appContext.noBackupFilesDir, ".glafira-test-key-owner-" + validRun.uppercase() + "-primary." + UUID.randomUUID() + ".tmp")
        ).onEach { it.writeText("unowned") }
        try {
            val activeDatabase = File(store.writableDatabase.path)
            val activeAliasMarker = fixtureKeyOwnerMarker(rollbackCipher.keyAlias, testRunId)
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("Current test database survives orphan reclamation", activeDatabase.exists())
            assertTrue("Current fixture owner marker survives orphan reclamation", activeAliasMarker.exists())
            assertTrue("Current fixture root ownership record survives orphan reclamation", fixtureRootOwnerMarker(testRoot).exists())
            assertFalse("Canonical interrupted registration is reclaimed", validTemp.exists())
            malformed.forEach { assertTrue("Malformed unrelated marker is preserved", it.exists()) }
        } finally {
            validTemp.delete()
            malformed.forEach { it.delete() }
        }
    }

    private suspend fun <T> withOwnedRollbackKey(block: suspend () -> T): T {
        assertNoActiveCoreWork()
        val runId = testRunId
        var markerPublished = false
        var primaryFailure: Throwable? = null
        try {
            // Set the flag inside the protected block: withTimeout can throw after the
            // block publishes the marker but before withFixtureLocks returns to its caller.
            withFixtureLocks {
                writeRollbackOwnerMarker(runId)
                markerPublished = true
            }
            return block()
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            if (markerPublished) {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        withFixtureLocks {
                            check(!Files.isSymbolicLink(testRoot.toPath()) &&
                                Files.isDirectory(testRoot.toPath(), LinkOption.NOFOLLOW_LINKS)
                            ) {
                                "Preserving fixture rollback evidence because its root is not a real directory."
                            }
                            val marker = rollbackOwnerMarker()
                            check(!Files.isSymbolicLink(marker.toPath())) {
                                "Preserving fixture rollback evidence because its owner marker is a symbolic link."
                            }
                            if (Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                marker.readText(Charsets.UTF_8) == runId
                            ) {
                                val noBackupDirectory = context.noBackupFilesDir
                                val journal = File(noBackupDirectory, "glafira-restore-journal")
                                // Keep test ownership metadata outside the production journal: committed recovery
                                // must reject unknown entries rather than treating fixture metadata as disposable.
                                val journalOwner = File(noBackupDirectory, "v3-reentry-journal-owner")
                                check(!Files.isSymbolicLink(noBackupDirectory.toPath()) &&
                                    !Files.isSymbolicLink(journal.toPath()) &&
                                    !Files.isSymbolicLink(journalOwner.toPath())
                                ) {
                                    "Preserving fixture rollback evidence because a recovery path is a symbolic link."
                                }
                                val journalExists = existsNoFollowOrFail(journal.toPath())
                                val journalOwnerExists = existsNoFollowOrFail(journalOwner.toPath())
                                if (primaryFailure != null && (journalExists || rollbackKeyExists())) {
                                    throw IllegalStateException(
                                        "Preserving fixture root, journal and fixture key after a failed test."
                                    )
                                }
                                if (journalExists) {
                                    check(Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                                        "Preserving fixture rollback evidence because the journal path is not a directory."
                                    }
                                    check(journalOwnerExists &&
                                        Files.isRegularFile(journalOwner.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                        journalOwner.readText(Charsets.UTF_8) == runId
                                    ) {
                                        "Refusing to claim or delete a rollback journal without matching fixture ownership."
                                    }
                                    // Keep the ownership journal until Keystore deletion succeeds.
                                    if (rollbackKeyExists()) deleteFixtureRollbackKey()
                                    deleteTreeWithoutFollowingLinks(journal.toPath())
                                } else {
                                    check(!rollbackKeyExists()) {
                                        "A fixture owner marker without its journal cannot authorize deletion of its fixture key."
                                    }
                                }
                                clearRollbackOwnerMarker(runId)
                            }
                        }
                    }
                } catch (cleanup: Throwable) {
                    if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
                }
            }
        }
    }

    private suspend fun restoreOwned(
        coordinator: GlafiraCoreBackupCoordinator,
        archive: File,
        passphrase: CharArray
    ): BackupVerification = withOwnedRollbackKey { coordinator.restore(archive, passphrase) }
    private suspend fun <T> withOwnedRestoreJournal(block: suspend () -> T): T = withOwnedRollbackKey(block)
    private fun deleteFixtureRollbackKey() {
        rollbackCipher.deleteKey()
    }

    private fun rollbackKeyExists(): Boolean = rollbackCipher.keyExists()
    private fun assertCauseContains(error: Throwable, expected: String) {
        val messages = generateSequence(error as Throwable?) { it.cause }.mapNotNull { it.message }.toList()
        assertTrue("Expected failure cause to contain '$expected', got: $messages", messages.any { expected in it })
    }
    private fun assertCauseType(error: Throwable, expected: Class<out Throwable>) {
        val causes = generateSequence(error as Throwable?) { it.cause }.toList()
        assertTrue(
            "Expected cause " + expected.name + ", got: " + causes.map { it.javaClass.name },
            causes.any { expected.isInstance(it) }
        )
    }

    private fun Throwable.hasFailureInCauseOrSuppressedGraph(predicate: (Throwable) -> Boolean): Boolean {
        val visited = mutableSetOf<Throwable>()
        fun visit(current: Throwable?): Boolean {
            if (current == null || !visited.add(current)) return false
            if (predicate(current)) return true
            if (visit(current.cause)) return true
            return current.suppressed.any(::visit)
        }
        return visit(this)
    }

    private fun task(id: String) = GlafiraTask(
        taskId = id,
        projectId = "backup-project",
        taskType = "project.read",
        payload = """{"record":"persist-me"}""",
        origin = "owner",
        createdAtMillis = 1_000L,
        updatedAtMillis = 1_000L,
        idempotencyKey = "backup-project:$id"
    )
    @Test
    fun markerPublishFailureLeavesNoActiveMarkerOrTemporaryFile() {
        val runId = UUID.randomUUID().toString()
        val marker = rollbackOwnerMarker(runId)
        assertFalse(marker.exists())
        assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(runId, beforePublish = { throw IOException("injected before atomic publish") })
        }
        assertFalse(marker.exists())
        assertTrue(marker.parentFile?.listFiles { file -> file.name.startsWith(".${marker.name}.") }?.isEmpty() != false)
    }

    @Test
    fun rollbackOwnerMarkerPartialWriteFailureLeavesNoPublishedMarker() {
        val runId = UUID.randomUUID().toString()
        val marker = rollbackOwnerMarker(runId)
        assertFalse(marker.exists())
        assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                runId,
                afterPartialWrite = { throw IOException("injected after partial marker write") }
            )
        }
        assertFalse("A partial temp marker must never be published", marker.exists())
        assertTrue(
            "A failed partial write must remove its temp file",
            marker.parentFile?.listFiles { file -> file.name.startsWith(".${marker.name}.") }?.isEmpty() != false
        )
    }

    @Test
    fun rollbackOwnerMarkerDirectorySyncFailureRetainsPublishedOwnerRecord() {
        val runId = UUID.randomUUID().toString()
        val marker = rollbackOwnerMarker(runId)
        assertFalse(marker.exists())
        assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                runId,
                beforeDirectorySync = { throw IOException("injected marker parent fsync failure") }
            )
        }
        assertTrue("A complete published marker must survive a parent fsync failure", marker.isFile)
        assertEquals("The published owner record remains complete", runId, marker.readText(Charsets.UTF_8))
        clearRollbackOwnerMarker(runId)
        assertFalse(marker.exists())
    }

    @Test
    fun coordinatorArchiveContainsCoreDatabaseSnapshot() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        try {
            val verification = coordinator.verify(archive, passphrase)
            assertEquals("Archive creation must enter the pending-delivery pause exactly once", 1, fixtureRuntimeHooks.pauseCount)
            assertTrue(verification.fileCount > 0)
            assertTrue(verification.totalBytes > 0)
        } finally {
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }
    @Test
    fun legacyArchiveWithoutCoreDatabaseIsRejectedBeforeRestore() = runBlocking {
        store.enqueue(task("existing-task"))
        val passphrase = disposablePassphrase()
        val legacyArchive = BackupArchive.create(context, passphrase)
        try {
            withOwnedRollbackKey {
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { isolatedCoordinator().restore(legacyArchive, passphrase) }
                }
                assertEquals("existing-task", store.getTask("existing-task")?.taskId)
            }
        } finally {
            legacyArchive.delete()
            passphrase.fill('\u0000')
        }
    }
    @Test
    fun restoreReturnsCoreTaskStateAndEncryptedResultFromSnapshot() = runBlocking {
        store.enqueue(task("backup-result-task"))
        assertEquals("backup-result-task", store.claimNext(nowMillis = 2_500L)?.taskId)
        assertTrue(store.persistCoreTaskResult(
            "backup-result-task",
            setOf(GlafiraTaskState.RUNNING),
            "result-preserved-by-backup",
            3_000L
        ))

        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        try {
            store.writableDatabase.delete(
                "core_task_results", "task_id = ?", arrayOf("backup-result-task")
            )
            assertNull(store.coreTaskResult("backup-result-task", "backup-project"))
            store.enqueue(task("second-task"))
            assertEquals("second-task", store.getTask("second-task")?.taskId)

            restoreOwned(coordinator, archive, passphrase)

            assertEquals(
                "result-preserved-by-backup",
                store.coreTaskResult("backup-result-task", "backup-project")?.result
            )
            assertNull(store.getTask("second-task"))
        } finally {
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun pendingDispatchUsesSharedRecoveryGuardForCommittedJournalAndPlaintextTemps() {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val committed = File(journal, "restore.committed")
        val plaintextDirectory = File(context.filesDir, ".glafira-core-snapshot")
        val replacement = File(context.filesDir, "dispatch-guard.restore-tmp")
        try {
            check(journal.mkdirs())
            committed.writeText("GLAFIRA_RESTORE_COMMITTED_V1")
            assertTrue("Committed recovery marker blocks queued remote dispatch",
                isPendingDispatchBlocked(context))
            check(journal.deleteRecursively())
            check(plaintextDirectory.mkdir())
            File(plaintextDirectory, "core-portable-v2.json").writeText("plaintext fixture")
            assertTrue("A plaintext portable snapshot blocks queued remote dispatch",
                isPendingDispatchBlocked(context))
            check(plaintextDirectory.deleteRecursively())
            BackupArchive.registerRestoreReplacementTemp(
                context,
                replacement.relativeTo(context.filesDir).invariantSeparatorsPath
            )
            replacement.writeText("partial decrypted replacement")
            assertTrue("A registered partial replacement blocks queued remote dispatch",
                isPendingDispatchBlocked(context))
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            check(!plaintextDirectory.exists() || plaintextDirectory.deleteRecursively())
            check(!replacement.exists() || replacement.delete())
            BackupArchive.cleanupRestoreReplacementTemps(context)
        }
    }

    @Test
    fun startupDiagnosticsInspectSuppliedRestoreRegistryAndBoundItsSize() {
        val registry = File(context.cacheDir, "custom-restore-registry-$testRunId.json")
        try {
            registry.writeText("""{"format":1,"paths":["owned.restore-tmp"]}""")
            assertTrue(
                "Diagnostics must inspect the supplied registry rather than the default app registry",
                recoveryPendingForDiagnostics(context, registryFile = registry)
            )

            registry.writeText("{malformed")
            assertThrows(IOException::class.java) {
                recoveryPendingForDiagnostics(context, registryFile = registry)
            }

            registry.writeText(" ".repeat(8 * 1024 * 1024 + 1))
            assertThrows(IOException::class.java) {
                recoveryPendingForDiagnostics(context, registryFile = registry)
            }

            registry.writeText("""{"format":1,"paths":[]}""")
            assertFalse(
                "A valid empty supplied registry is the clean-state sentinel",
                recoveryPendingForDiagnostics(context, registryFile = registry)
            )
        } finally {
            check(!registry.exists() || registry.delete())
        }
    }

    @Test
    fun restoreTempCleanupRetriesParentSyncAfterFileWasAlreadyDeleted() {
        var primaryFailure: Throwable? = null
        val relative = "restore-fsync-fixture-$testRunId.restore-tmp"
        val replacement = File(context.filesDir, relative)
        val syncedDirectories = mutableListOf<File>()
        var failFirstSync = true
        try {
            BackupArchive.registerRestoreReplacementTemp(context, relative)
            replacement.writeText("owned decrypted fixture")
            assertThrows(IOException::class.java) {
                BackupArchive.cleanupRestoreReplacementTemps(context) { directory ->
                    if (failFirstSync) {
                        failFirstSync = false
                        throw IOException("injected parent directory fsync failure")
                    }
                    syncedDirectories += directory
                }
            }
            assertFalse("The first cleanup attempt deletes the owned temp before fsync fails", replacement.exists())
            assertTrue("The registry must remain until the parent deletion is durable",
                BackupArchive.hasRestoreReplacementTemps(context))
            BackupArchive.cleanupRestoreReplacementTemps(context) { directory ->
                syncedDirectories += directory
            }
            assertTrue(
                "Retry must fsync the replacement parent even though the temp file is already absent",
                syncedDirectories.any { it.canonicalFile == context.filesDir.canonicalFile }
            )
            assertTrue(
                "Retry must fsync the registry parent before publishing an empty durable registry",
                syncedDirectories.any { it.canonicalFile == context.noBackupFilesDir.canonicalFile }
            )
            assertTrue("The empty registry remains as a durable completion record",
                File(context.noBackupFilesDir, ".glafira-restore-temp-registry.json").isFile)
            assertFalse("An empty durable registry clears recovery pending",
                BackupArchive.hasRestoreReplacementTemps(context))
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            try {
                check(!replacement.exists() || replacement.delete())
            } catch (failure: Throwable) {
                cleanupFailure = failure
            }
            try {
                BackupArchive.cleanupRestoreReplacementTemps(context)
            } catch (failure: Throwable) {
                if (cleanupFailure == null) cleanupFailure = failure else cleanupFailure.addSuppressed(failure)
            }
            cleanupFailure?.let { cleanup ->
                val primary = primaryFailure
                if (primary != null) primary.addSuppressed(cleanup) else throw cleanup
            }
        }
    }

    @Test
    fun sharedInterruptedRestoreGuardRejectsJournalSymlinkWithoutMarkers() {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val target = File(context.cacheDir, "markerless-journal-symlink-target").apply { check(mkdirs()) }
        try {
            Files.createSymbolicLink(journal.toPath(), target.toPath())
            assertTrue(
                "A symlinked journal must fail closed so callers show recovery instead of crashing",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)
            )
        } finally {
            Files.deleteIfExists(journal.toPath())
            check(!target.exists() || target.deleteRecursively())
        }
    }

    @Test
    fun unregisteredRestoreTempDirectoryIsPreservedWithoutBlockingCore() = runBlocking {
        val unknown = File(context.filesDir, "archive-owned.restore-tmp")
        val child = File(unknown, "ordinary-data.json")
        val passphrase = disposablePassphrase()
        try {
            check(unknown.mkdir())
            child.writeText("ordinary archive directory must survive")
            assertFalse("An unregistered archive path ending in .restore-tmp is not an interrupted replacement",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertEquals("ordinary archive directory must survive", child.readText(Charsets.UTF_8))
            assertTrue(unknown.isDirectory)
        } finally {
            check(!unknown.exists() || unknown.deleteRecursively())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoverRemovesDanglingRollbackTempSymlinkWhenTargetIsAbsent() = runBlocking {
        val stale = File(context.cacheDir, "glafira-rollback-recovery-dangling-only.tmp")
        val missingTarget = File(context.cacheDir, "rollback-recovery-missing-target-$testRunId")
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(stale.toPath(), missingTarget.toPath())
            assertTrue("The dangling link itself must keep recovery pending",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertTrue(Files.isSymbolicLink(stale.toPath()))
            assertFalse(missingTarget.exists())
            isolatedCoordinator().recover(passphrase)
            assertFalse(Files.exists(stale.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertFalse("Recovery must not create or follow the missing target", missingTarget.exists())
        } finally {
            Files.deleteIfExists(stale.toPath())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoveryRejectsDatabaseSymlinkWithoutConsumingItsTarget() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        File(journal, "restore.pending").writeText("GLAFIRA_RESTORE_ROLLBACK_V3")
        val target = File(context.cacheDir, "rollback-database-target-$testRunId").apply {
            writeText("database target must survive")
        }
        val database = File(journal, "database.db")
        File(journal, "files.glb").writeText("regular archive placeholder")
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(database.toPath(), target.toPath())
            val failure = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue(failure.message.orEmpty().contains("Повреждён журнал восстановления"))
            assertEquals("database target must survive", target.readText())
            assertTrue(Files.isSymbolicLink(database.toPath()))
        } finally {
            Files.deleteIfExists(database.toPath())
            check(!journal.exists() || journal.deleteRecursively())
            check(target.delete())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoveryRejectsArchiveSymlinkWithoutConsumingItsTarget() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        File(journal, "restore.pending").writeText("GLAFIRA_RESTORE_ROLLBACK_V3")
        File(journal, "database.db").writeText("regular database placeholder")
        val target = File(context.cacheDir, "rollback-archive-target-$testRunId").apply {
            writeText("archive target must survive")
        }
        val archive = File(journal, "files.glb")
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(archive.toPath(), target.toPath())
            val failure = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue(failure.message.orEmpty().contains("Повреждён журнал восстановления"))
            assertEquals("archive target must survive", target.readText())
            assertTrue(Files.isSymbolicLink(archive.toPath()))
        } finally {
            Files.deleteIfExists(archive.toPath())
            check(!journal.exists() || journal.deleteRecursively())
            check(target.delete())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun selectedArchiveCleanupFailureDoesNotClaimCoreRecoveryIsPending() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        var leftover: File? = null
        try {
            store.enqueue(task("selected-archive-cleanup-result"))
            fixtureRuntimeHooks.beforeSelectedArchiveCleanupAction = { selected ->
                check(selected.delete())
                check(selected.mkdir())
                File(selected, "encrypted-copy-cleanup-canary").writeText("keep until owner cleanup")
                leftover = selected
            }
            val failure = assertThrows(CommittedRestoreArchiveCleanupException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            assertTrue(failure.verification.fileCount > 0)
            assertEquals(leftover?.absolutePath, failure.archivePath)
            assertTrue("The leftover is an encrypted cache copy, not a recovery journal",
                leftover?.isDirectory == true)
            assertFalse("Core must not be blocked when only the selected encrypted copy remains",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertFalse("Queued dispatch must not be blocked by an already committed restore",
                isPendingDispatchBlocked(context))
        } finally {
            fixtureRuntimeHooks.beforeSelectedArchiveCleanupAction = null
            leftover?.deleteRecursively()
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun pendingRollbackPreservesUnknownSnapshotDataBeforeApplyingSafetyArchive() = runBlocking {
        store.enqueue(task("must-survive-unknown-snapshot"))
        val passphrase = disposablePassphrase()
        val coordinator = isolatedCoordinator()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        val plaintextExport = File(snapshotDirectory, "core-portable-v2.json")
        val unknown = File(snapshotDirectory, "operator-canary.bin")
        try {
            coordinator.prepareRollback(passphrase)
            check(snapshotDirectory.mkdirs())
            plaintextExport.writeText("known plaintext export")
            unknown.writeText("operator data must survive")
            val failure = assertThrows(IllegalStateException::class.java) {
                runBlocking { coordinator.recover(passphrase) }
            }
            assertTrue("Recovery preserves the unknown-snapshot IOException as the failure cause",
                failure.cause is IOException &&
                    failure.cause?.message.orEmpty().contains("посторонние данные"))
            assertFalse("Known plaintext export is removed before safety restore", plaintextExport.exists())
            assertEquals("operator data must survive", unknown.readText(Charsets.UTF_8))
            assertTrue("Unknown staging data remains and keeps the journal", snapshotDirectory.isDirectory)
            assertTrue(File(journal, "restore.pending").isFile)
            assertTrue(File(journal, "database.db").isFile)
            assertTrue(File(journal, "files.glb").isFile)
            assertEquals("must-survive-unknown-snapshot",
                store.getTask("must-survive-unknown-snapshot")?.taskId)

            check(unknown.delete())
            coordinator.recover(passphrase)
            assertFalse(snapshotDirectory.exists())
            assertFalse(journal.exists())
            assertFalse(rollbackCipher.keyExists())
            assertEquals("must-survive-unknown-snapshot",
                store.getTask("must-survive-unknown-snapshot")?.taskId)
        } finally {
            check(!snapshotDirectory.exists() || snapshotDirectory.deleteRecursively())
            check(!journal.exists() || journal.deleteRecursively())
            rollbackCipher.deleteKey()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoveryCleansOrphanedPlaintextExportAndPreservesUnknownStagingData() = runBlocking {
        val directory = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        val export = File(context.filesDir, GlafiraPortableCoreSnapshot.PATH).apply {
            writeText("orphaned plaintext export")
        }
        val passphrase = disposablePassphrase()
        try {
            assertTrue("An orphaned portable snapshot must keep Core blocked",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse(export.exists())
            assertFalse(directory.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))

            check(directory.mkdirs())
            export.writeText("orphaned plaintext export")
            val unknown = File(directory, "operator-canary.bin").apply { writeText("preserve") }
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertFalse("Known plaintext export is removed even when an unknown sibling remains", export.exists())
            assertEquals("preserve", unknown.readText())
            assertTrue("Unknown staging data continues to block Core", GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            passphrase.fill(0.toChar())
            check(!directory.exists() || directory.deleteRecursively())
        }
    }

    @Test
    fun emptyRestoreJournalKeepsRecoveryVisibleUntilMarkerlessCleanupCompletes() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val passphrase = disposablePassphrase()
        try {
            assertTrue(
                "An empty journal is still evidence of interrupted preparation",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)
            )
            isolatedCoordinator().recover(passphrase)
            assertFalse("Recovery removes the empty markerless journal", journal.exists())
            assertFalse(
                "The independent cleanup marker is also removed after its parent sync",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)
            )
        } finally {
            passphrase.fill(0.toChar())
            check(!journal.exists() || journal.deleteRecursively())
            File(context.noBackupFilesDir, ".glafira-restore-cleanup.pending").delete()
            File(context.noBackupFilesDir, ".glafira-restore-cleanup.pending.tmp").delete()
        }
    }

    @Test
    fun markerlessUnknownJournalEntriesKeepRecoveryBlockedAndArePreserved() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val unexpected = File(journal, "operator-evidence.txt").apply { writeText("must remain for inspection") }
        val passphrase = disposablePassphrase()
        try {
            assertTrue("Markerless unknown journal entries must keep recovery pending",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertEquals("must remain for inspection", unexpected.readText())
            assertTrue(journal.isDirectory)
        } finally {
            passphrase.fill(0.toChar())
            check(!journal.exists() || journal.deleteRecursively())
        }
    }

    @Test
    fun recoverRejectsDanglingPendingMarkerWithoutDeletingRollbackEvidence() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val marker = File(journal, "restore.pending")
        val rollbackDatabase = File(journal, "database.db").apply { writeText("rollback database evidence") }
        val rollbackArchive = File(journal, "files.glb").apply { writeText("rollback archive evidence") }
        val danglingTarget = File(context.cacheDir, "missing-restore-pending-target")
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(marker.toPath(), danglingTarget.toPath())
            assertTrue("A dangling marker link must still surface recovery as pending",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue("Rollback database evidence must remain untouched", rollbackDatabase.isFile)
            assertTrue("Rollback archive evidence must remain untouched", rollbackArchive.isFile)
            assertTrue("The dangling marker itself must remain for owner inspection", Files.isSymbolicLink(marker.toPath()))
        } finally {
            Files.deleteIfExists(marker.toPath())
            check(!journal.exists() || journal.deleteRecursively())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun cleanupRestoreReplacementTempsRejectsIntermediateSymlinkWithoutFollowingTarget() {
        val nested = File(context.filesDir, "restore-path-symlink-$testRunId")
        val targetDirectory = File(context.cacheDir, "restore-path-target-$testRunId")
        val target = File(targetDirectory, "item.restore-tmp")
        val relative = "restore-path-symlink-$testRunId/item.restore-tmp"
        try {
            check(nested.mkdir())
            check(targetDirectory.mkdir())
            target.writeText("must survive intermediate symlink")
            BackupArchive.registerRestoreReplacementTemp(context, relative)
            check(nested.delete())
            Files.createSymbolicLink(nested.toPath(), targetDirectory.toPath())
            assertThrows(IOException::class.java) {
                BackupArchive.cleanupRestoreReplacementTemps(context)
            }
            assertEquals("must survive intermediate symlink", target.readText())
            assertTrue("The registry remains until a safe cleanup can complete",
                BackupArchive.hasRestoreReplacementTemps(context))
        } finally {
            Files.deleteIfExists(nested.toPath())
            check(!target.exists() || target.delete())
            check(!targetDirectory.exists() || targetDirectory.delete())
            runCatching { BackupArchive.cleanupRestoreReplacementTemps(context) }
        }
    }

    @Test
    fun cleanupRestoreReplacementTempsRejectsFilesDirRootSymlinkBeforeCanonicalization() {
        val targetDirectory = File(context.cacheDir, "restore-root-symlink-target-$testRunId")
        val target = File(targetDirectory, "owned.restore-tmp")
        val symlinkRoot = File(context.cacheDir, "restore-files-root-link-$testRunId")
        val relative = "owned.restore-tmp"
        try {
            check(targetDirectory.mkdir())
            target.writeText("outside filesDir must survive")
            Files.createSymbolicLink(symlinkRoot.toPath(), targetDirectory.toPath())
            val linkedContext = object : ContextWrapper(context) {
                override fun getFilesDir(): File = symlinkRoot
            }
            BackupArchive.registerRestoreReplacementTemp(linkedContext, relative)
            assertThrows(IOException::class.java) {
                BackupArchive.cleanupRestoreReplacementTemps(linkedContext)
            }
            assertEquals("outside filesDir must survive", target.readText())
            assertTrue(BackupArchive.hasRestoreReplacementTemps(context))
        } finally {
            Files.deleteIfExists(symlinkRoot.toPath())
            check(!target.exists() || target.delete())
            check(!targetDirectory.exists() || targetDirectory.delete())
            runCatching { BackupArchive.cleanupRestoreReplacementTemps(context) }
        }
    }

    @Test
    fun recoverRemovesDanglingRollbackTempSymlinkWithoutFollowingTarget() = runBlocking {
        val stale = File(context.cacheDir, "glafira-rollback-recovery-dangling.tmp")
        val target = File(context.cacheDir, "rollback-recovery-target-canary").apply {
            writeText("symlink target must survive recovery")
        }
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(stale.toPath(), target.toPath())
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse(Files.exists(stale.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertEquals("symlink target must survive recovery", target.readText())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            Files.deleteIfExists(stale.toPath())
            check(!target.exists() || target.delete())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun invalidCommittedMarkerCreatedDuringActiveRestoreNeverConfirmsCommit() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val committed = File(journal, "restore.committed")
        val database = File(journal, "database.db")
        val safetyArchive = File(journal, "files.glb")
        store.enqueue(task("live-only-before-malformed-commit"))
        try {
            fixtureRuntimeHooks.beforePauseForRestoreAction = {
                check(journal.isDirectory || journal.mkdirs())
                committed.writeText("not-a-committed-marker")
                database.writeText("rollback database evidence")
                safetyArchive.writeText("rollback archive evidence")
                throw IOException("injected failure after selected archive application")
            }
            val failure = assertThrows(IOException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            assertTrue("The selected archive must have been applied before the malformed marker was injected",
                store.getTask("live-only-before-malformed-commit") == null)
            assertFalse("A malformed marker created on the active restore path must not confirm commit",
                failure is CommittedRestoreCleanupPendingException)
            assertEquals("not-a-committed-marker", committed.readText())
            assertEquals("rollback database evidence", database.readText())
            assertEquals("rollback archive evidence", safetyArchive.readText())
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            fixtureRuntimeHooks.beforePauseForRestoreAction = null
            check(!journal.exists() || journal.deleteRecursively())
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoverRejectsDanglingCommittedMarkerWithoutDeletingRollbackEvidence() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val marker = File(journal, "restore.committed")
        val rollbackDatabase = File(journal, "database.db").apply { writeText("rollback database evidence") }
        val rollbackArchive = File(journal, "files.glb").apply { writeText("rollback archive evidence") }
        val danglingTarget = File(context.cacheDir, "missing-restore-committed-target")
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(marker.toPath(), danglingTarget.toPath())
            assertTrue("A dangling committed marker link must still surface recovery as pending",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue("Rollback database evidence must remain untouched", rollbackDatabase.isFile)
            assertTrue("Rollback archive evidence must remain untouched", rollbackArchive.isFile)
            assertTrue("The dangling committed marker itself must remain for owner inspection", Files.isSymbolicLink(marker.toPath()))
        } finally {
            Files.deleteIfExists(marker.toPath())
            check(!journal.exists() || journal.deleteRecursively())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoverRetainsPublicUnitReturnType() = runBlocking {
        val passphrase = disposablePassphrase()
        try {
            val result: Any? = isolatedCoordinator().recover(passphrase)
            assertEquals(Unit, result)
        } finally {
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun failedRestorePreflightStillRemovesStalePlaintextPortableExport() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val journalTarget = File(context.cacheDir, "failed-preflight-journal-target").apply { check(mkdirs()) }
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        val plaintextExport = File(snapshotDirectory, "core-portable-v2.json").apply {
            writeText("stale plaintext snapshot from an earlier failed export")
        }
        try {
            Files.createSymbolicLink(journal.toPath(), journalTarget.toPath())
            assertThrows(IOException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            assertFalse("Preflight failure must not leave a stale plaintext export", plaintextExport.exists())
            assertFalse("The now-empty snapshot directory must be removed", snapshotDirectory.exists())
            assertTrue("The unexpected journal symlink target must remain untouched", journalTarget.isDirectory)
        } finally {
            Files.deleteIfExists(journal.toPath())
            check(!journalTarget.exists() || journalTarget.deleteRecursively())
            check(!snapshotDirectory.exists() || snapshotDirectory.deleteRecursively())
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun interruptedCommittedMarkerRepublishTempIsRecoveredOnNextPass() = runBlocking {
        store.enqueue(task("republish-selected-backup"))
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        store.enqueue(task("republish-created-after-backup"))
        var republishFaultObserved = false
        try {
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 1
            fixtureRuntimeHooks.failCommittedMarkerRepublishBeforeRenameOnce = true
            fixtureRuntimeHooks.beforeCommittedMarkerRepublishAction = {
                val temporary = File(journal, "restore.committed.republish.tmp")
                val committed = File(journal, "restore.committed")
                assertTrue("The durable republish temp must exist before rename", temporary.isFile)
                assertEquals("The republish temp contains the complete commit value",
                    "GLAFIRA_RESTORE_COMMITTED_V1", temporary.readText(Charsets.UTF_8))
                assertFalse("The test observes the gap before the committed marker is republished",
                    committed.exists())
                republishFaultObserved = true
            }

            val verification = coordinator.restore(archive, passphrase)

            assertTrue("The injected pre-rename interruption must actually run", republishFaultObserved)
            assertTrue("The selected archive was restored", verification.fileCount > 0)
            assertNotNull(store.getTask("republish-selected-backup"))
            assertNull("Post-backup task must not survive the selected restore",
                store.getTask("republish-created-after-backup"))
            assertFalse("Recovery must consume the interrupted republish temp and remove the journal", journal.exists())
            assertFalse("No committed recovery state may remain after the retry",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 0
            fixtureRuntimeHooks.failCommittedMarkerRepublishBeforeRenameOnce = false
            fixtureRuntimeHooks.beforeCommittedMarkerRepublishAction = null
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun committedMarkerIsRestoredWhenJournalDirectoryRemovalFails() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        store.enqueue(task("committed-journal-directory-delete"))
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            fixtureRuntimeHooks.committedMarkerPresenceAtCleanup.clear()
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 1
            val verification = coordinator.restore(archive, passphrase)
            assertTrue("The completed restore verification is returned after cleanup retry",
                verification.fileCount > 0)
            assertEquals("The injected directory-delete failure is consumed by the retry",
                0, fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount)
            assertTrue("The retry enters committed cleanup after marker republication",
                fixtureRuntimeHooks.committedMarkerPresenceAtCleanup.size >= 2 &&
                    fixtureRuntimeHooks.committedMarkerPresenceAtCleanup[1])
            assertFalse("The retry removes the committed journal before restore returns", journal.exists())
            assertTrue("The restored task remains committed", store.getTask("committed-journal-directory-delete") != null)
        } finally {
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 0
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedRestoreSurfacesJournalCleanupFailureWithoutRepeatingSnapshotDeletion() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        store.enqueue(task("live-state-before-committed-cleanup"))
        fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls = 0
        fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls = 0
        fixtureRuntimeHooks.journalDirectorySyncCalls = 0
        fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 2
        fixtureRuntimeHooks.armJournalDirectorySyncFailureAfterSnapshotCleanup = true
        try {
            val failure = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            assertNull(
                "The live-only task must be removed when the selected archive is committed",
                store.getTask("live-state-before-committed-cleanup")
            )
            assertTrue(
                "The distinct result must carry the committed restore verification",
                failure.verification.fileCount > 0
            )
            assertTrue(
                "A committed restore with incomplete journal cleanup must not be reported as success",
                failure.message.orEmpty().contains("Восстановление завершено")
            )
            val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
            assertTrue(
                "If cleanup leaves the journal directory behind, a committed marker must remain to retry recovery",
                !journal.exists() || File(journal, "restore.committed").isFile
            )
            assertEquals(
                "The portable snapshot parent must be synced once; the catch path must not repeat deletion",
                1,
                fixtureRuntimeHooks.plaintextSnapshotCleanupParentSyncCalls
            )
            assertEquals(
                "Preflight and staging cleanup each require a filesDir parent barrier",
                2,
                fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls
            )
            val expectedPreferencesPath = File(
                File(context.applicationInfo.dataDir, "shared_prefs"), "glafira_prefs.xml"
            ).canonicalPath
            assertTrue(
                "The exact allowlisted preferences XML file must be fsynced before its shared_prefs parent barrier",
                expectedPreferencesPath in fixtureRuntimeHooks.restoredPreferencesFileSyncTrace
            )
            assertTrue(
                "The restored allowlisted preferences payload requires its own shared_prefs parent barrier",
                fixtureRuntimeHooks.directorySyncTrace.count { it == "sharedPrefsFixture" } >= 1
            )
            fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 0
            fixtureRuntimeHooks.journalDirectorySyncFailureArmed = false
            isolatedCoordinator().recover(passphrase)
            assertFalse("A later recovery pass clears the retained committed journal",
                File(context.noBackupFilesDir, "glafira-restore-journal").exists())
        } finally {
            fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 0
            fixtureRuntimeHooks.armJournalDirectorySyncFailureAfterSnapshotCleanup = false
            fixtureRuntimeHooks.journalDirectorySyncFailureArmed = false
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun failedRestoreRemovesPlaintextExportWhenRollbackAlsoFails() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        // The selected archive intentionally lacks this task. A failed rollback must restore
        // the pre-restore database rather than leave the selected archive's state in place.
        store.enqueue(task("restore-failure-existing-task"))
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        try {
            withOwnedRollbackKey {
                val originalRestoreFailure = IOException("injected original restore failure")
                fixtureRuntimeHooks.pauseFailure = originalRestoreFailure
                fixtureRuntimeHooks.failPauseForRestoreCount = 2
                fixtureRuntimeHooks.armPlaintextSnapshotDirectorySyncBeforeRollbackCleanup = true
                val failure = assertThrows(IOException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertSame("Cleanup must not replace the original restore failure", originalRestoreFailure, failure)
                assertTrue("The rollback failure remains attached to the original restore failure",
                    failure.suppressed.any { it is IllegalStateException })
                val cleanupFailureObserved = failure.suppressed.any { outer ->
                    outer.hasFailureInCauseOrSuppressedGraph { nested ->
                        nested is IOException && nested.message?.contains("parent-directory fsync") == true
                    }
                }
                assertTrue(
                    "Catch-path plaintext cleanup fsync failure remains attached to the original restore failure " +
                        "(parentCalls=${fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls}, " +
                        "parentCompleted=${fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls}, " +
                        "snapshotAbsent=${fixtureRuntimeHooks.plaintextSnapshotAbsentAtParentDirectorySyncFailure}, " +
                        "failureArmed=${fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce}, " +
                        "syncTrace=${fixtureRuntimeHooks.directorySyncTrace}, " +
                        "suppressed=${failure.suppressed.map { it.javaClass.simpleName + ":" + it.message }})",
                    cleanupFailureObserved
                )
                assertTrue("Catch-path cleanup removed the snapshot before attempting its parent fsync",
                    fixtureRuntimeHooks.plaintextSnapshotAbsentAtParentDirectorySyncFailure)
                assertFalse("Failed restore must not leave its plaintext snapshot directory", snapshotDirectory.exists())
                assertTrue("Rollback journal remains available for owner recovery", File(journal, "restore.pending").isFile)
                assertTrue("Original Core task remains present after failed restore",
                    store.getTask("restore-failure-existing-task") != null)
                store.enqueue(task("live-only-after-failed-rollback"))
                assertNotNull(
                    "The live-only task is present before owner recovery begins",
                    store.getTask("live-only-after-failed-rollback")
                )
                fixtureRuntimeHooks.failPauseForRestoreCount = 0
                fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce = false
                fixtureRuntimeHooks.armPlaintextSnapshotDirectorySyncBeforeRollbackCleanup = false
                isolatedCoordinator().recover(passphrase)
                assertFalse("Owner recovery clears the retained rollback journal", journal.exists())
                assertNotNull(
                    "Owner recovery preserves the task from the original pre-restore snapshot",
                    store.getTask("restore-failure-existing-task")
                )
                assertNull(
                    "Owner recovery removes tasks enqueued after the failed rollback snapshot",
                    store.getTask("live-only-after-failed-rollback")
                )
                assertTrue("Original Core task remains present after owner recovery",
                    store.getTask("restore-failure-existing-task") != null)
            }
        } finally {
            fixtureRuntimeHooks.failPauseForRestoreCount = 0
            fixtureRuntimeHooks.armPlaintextSnapshotDirectorySyncBeforeRollbackCleanup = false
            fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce = false
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun restoreResetsRunningTasksAndDropsSourceDeviceLeasesAndAuthority() = runBlocking {
        store.enqueue(task("running-task"))
        assertEquals("running-task", store.claimNext(nowMillis = 2_500L)?.taskId)
        store.writableDatabase.insertOrThrow(
            "core_desktop_leases", null,
            android.content.ContentValues().apply {
                put("task_id", "running-task")
                put("device_id", "source-device")
                put("lease_id", "source-lease")
                put("fencing_token", 7L)
                put("lease_expires_at", 9_000L)
                put("attempt_count", 1)
                put("updated_at", 2_500L)
            }
        )
        store.writableDatabase.insertOrThrow(
            "core_desktop_nodes", null,
            android.content.ContentValues().apply {
                put("device_id", "source-device")
                put("last_seen_at", 2_500L)
                put("capabilities_json", """["research"]""")
                put("max_parallel_tasks", 1)
            }
        )

        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        try {
            store.enqueue(task("temporary-task"))
            // The first post-commit cleanup is interrupted; restore() must retry cleanup
            // and still report success because this exact restore attempt was committed.
            fixtureRuntimeHooks.failCommittedCleanupOnce = true
            restoreOwned(coordinator, archive, passphrase)

            val restored = store.getTask("running-task")
            assertEquals(GlafiraTaskState.WAITING_FOR_OWNER, restored?.state)
            assertEquals("RESTORED_REQUIRES_OWNER_REVIEW", restored?.lastError)
            assertEquals(0, store.writableDatabase.rawQuery(
                "SELECT COUNT(*) FROM core_desktop_leases", null
            ).use { it.moveToFirst(); it.getInt(0) })
            assertEquals(0, store.writableDatabase.rawQuery(
                "SELECT COUNT(*) FROM core_desktop_nodes", null
            ).use { it.moveToFirst(); it.getInt(0) })
            assertNull(store.getTask("temporary-task"))
        } finally {
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun exportRejectsUnknownCoreTablesInsteadOfSilentlyOmittingThem(): Unit = runBlocking {
        store.writableDatabase.execSQL(
            "CREATE TABLE core_future_sensitive (id TEXT PRIMARY KEY, secret TEXT NOT NULL)"
        )
        val passphrase = disposablePassphrase()
        try {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { isolatedCoordinator().create(passphrase) }
            }
        } finally {
            store.writableDatabase.execSQL("DROP TABLE core_future_sensitive")
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun portableRestoreInsertFailureRollsBackDatabaseAndKeepsCurrentQueue(): Unit = runBlocking {
        store.enqueue(task("backup-result-task"))
        assertEquals("backup-result-task", store.claimNext(nowMillis = 2_500L)?.taskId)
        assertTrue(store.persistCoreTaskResult(
            "backup-result-task",
            setOf(GlafiraTaskState.RUNNING),
            "known-good-result",
            3_000L
        ))
        val trace = GlafiraCoreTraceStore(store)
        trace.append(GlafiraCoreTraceDraft(
            eventId = "restore-failure-trace",
            projectId = "backup-project",
            taskId = "backup-result-task",
            correlationId = "restore-failure-correlation",
            occurredAtMillis = 3_500L,
            actorType = GlafiraCoreTraceActorType.CORE,
            actorId = "core-main",
            component = "BackupCoordinator",
            eventType = GlafiraCoreTraceEventType.TASK_SUCCEEDED,
            actionCode = "core.result.committed"
        ))

        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        try {
            store.enqueue(task("created-after-backup"))
        val expectedTraceEventIds = trace.query(
            GlafiraCoreTraceQuery("backup-project"),
            GlafiraCoreTraceAccessContext("backup-project", allowProjectEvents = true)
        ).events.map { it.eventId }

            store.writableDatabase.execSQL("""
                CREATE TRIGGER inject_portable_restore_result_failure
                BEFORE INSERT ON core_task_results
                BEGIN
                    SELECT RAISE(ABORT, 'injected-portable-restore-result-failure');
                END
            """.trimIndent())

            withOwnedRestoreJournal {
                val restoreFailure = assertThrows(android.database.sqlite.SQLiteException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertCauseContains(restoreFailure, "injected-portable-restore-result-failure")
                assertEquals(
                    "known-good-result",
                    store.coreTaskResult("backup-result-task", "backup-project")?.result
                )
                assertEquals("created-after-backup", store.getTask("created-after-backup")?.taskId)
                assertFalse(File(context.noBackupFilesDir, "glafira-restore-journal/restore.pending").exists())
                assertEquals(expectedTraceEventIds, trace.query(
                    GlafiraCoreTraceQuery("backup-project"),
                    GlafiraCoreTraceAccessContext("backup-project", allowProjectEvents = true)
                ).events.map { it.eventId })
                assertThrows(android.database.sqlite.SQLiteException::class.java) {
                    store.writableDatabase.delete(GlafiraCoreTraceStore.TABLE, "event_id = ?", arrayOf("restore-failure-trace"))
                }
                assertEquals(2, store.readableDatabase.rawQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name IN ('core_trace_task_created', 'core_trace_task_state_changed')",
                    null
                ).use { it.moveToFirst(); it.getInt(0) })
                store.writableDatabase.execSQL("DROP TRIGGER inject_portable_restore_result_failure")
            }
        } finally {
            store.writableDatabase.execSQL("DROP TRIGGER IF EXISTS inject_portable_restore_result_failure")
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun portableBackupRestoresAppendOnlyTraceEventsAndReinstatesGuards() = runBlocking {
        val trace = GlafiraCoreTraceStore(store)
        val original = GlafiraCoreTraceDraft(
            eventId = "backup-trace-before",
            projectId = "backup-trace-project",
            correlationId = "backup-trace-correlation",
            occurredAtMillis = 10_000L,
            actorType = GlafiraCoreTraceActorType.SYSTEM,
            actorId = "system",
            component = "core",
            eventType = GlafiraCoreTraceEventType.BACKUP_STARTED,
            actionCode = "BACKUP_STARTED",
            dataClassification = GlafiraCoreTraceDataClassification.INTERNAL
        )
        trace.append(original)

        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        try {
            trace.append(original.copy(
                eventId = "backup-trace-after",
                correlationId = "backup-trace-after-correlation",
                occurredAtMillis = 20_000L,
                eventType = GlafiraCoreTraceEventType.BACKUP_VERIFIED,
                actionCode = "BACKUP_VERIFIED"
            ))

            restoreOwned(coordinator, archive, passphrase)

            val restored = trace.query(
                GlafiraCoreTraceQuery("backup-trace-project"),
                GlafiraCoreTraceAccessContext("backup-trace-project", allowProjectEvents = true)
            )
            assertEquals(listOf("backup-trace-before"), restored.events.map { it.eventId })
            assertTrue(store.readableDatabase.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND name = 'core_trace_task_created'",
                null
            ).use { it.moveToFirst() })
            assertTrue(store.readableDatabase.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND name = 'core_trace_task_state_changed'",
                null
            ).use { it.moveToFirst() })
            assertThrows(SQLiteException::class.java) {
                store.writableDatabase.delete(
                    GlafiraCoreTraceStore.TABLE,
                    "event_id = ?",
                    arrayOf("backup-trace-before")
                )
            }
        } finally {
            archive.delete()
            passphrase.fill('\u0000')
        }
        Unit
    }

    @Test
    fun wrongPassphraseLeavesCurrentCoreQueueUntouched() = runBlocking {
        store.enqueue(task("must-remain"))
        val coordinator = isolatedCoordinator()
        val correctPassphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
        val wrongPassphrase = "GLAFIRA-wrong-passphrase-2026".toCharArray()
        val archive = coordinator.create(correctPassphrase)
        try {
            withOwnedRollbackKey {
                val failure = assertThrows(Exception::class.java) {
                    runBlocking { coordinator.restore(archive, wrongPassphrase) }
                }
                assertCauseType(failure, AEADBadTagException::class.java)
                assertEquals("must-remain", store.getTask("must-remain")?.taskId)
            }
        } finally {
            archive.delete()
            correctPassphrase.fill('\u0000')
            wrongPassphrase.fill('\u0000')
        }
    }

    @Test
    fun truncatedAesGcmTagIsRejectedDuringVerification() {
        val passphrase = disposablePassphrase()
        val archive = BackupArchive.create(context, passphrase)
        val truncated = File(context.cacheDir, "glafira-truncated-test.glb")
        try {
            archive.copyTo(truncated, overwrite = true)
            RandomAccessFile(truncated, "rw").use { file -> file.setLength(file.length() - 1L) }
            assertThrows(Exception::class.java) {
                BackupArchive.verify(context, truncated, passphrase)
            }
        } finally {
            archive.delete()
            truncated.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun archiveFromAnotherApplicationIdIsRejected() {
        val passphrase = disposablePassphrase()
        val otherAppContext = object : ContextWrapper(context) {
            override fun getPackageName(): String = "com.example.other.glafira"
        }
        val foreignArchive = BackupArchive.create(otherAppContext, passphrase)
        try {
            assertThrows(IllegalArgumentException::class.java) {
                BackupArchive.verify(context, foreignArchive, passphrase)
            }
        } finally {
            foreignArchive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun requiredArchivePathRejectsTraversalBeforeReadingArchive() {
        val passphrase = disposablePassphrase()
        val nonexistent = File(context.cacheDir, "not-created.glb")
        try {
            assertThrows(IllegalArgumentException::class.java) {
                BackupArchive.verifyContains(context, nonexistent, passphrase, "../glafira_core_tasks.db")
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun interruptedCleanupMarkerPublicationKeepsRecoveryVisible() {
        val markerTemporary = File(
            context.noBackupFilesDir,
            ".glafira-restore-cleanup.pending.tmp"
        )
        try {
            markerTemporary.writeText("GLAFIRA_RESTORE_MARKERLESS_CLEANUP_V1")
            assertTrue(
                "A durable or partially published cleanup marker must keep recovery visible",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)
            )
        } finally {
            markerTemporary.delete()
        }
    }

    @Test
    fun markerlessRecoveryRepairsTruncatedTempAndRemovesDuplicateTempMarker() = runBlocking {
        val passphrase = disposablePassphrase()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val marker = File(context.noBackupFilesDir, ".glafira-restore-cleanup.pending")
        val temporary = File(context.noBackupFilesDir, ".glafira-restore-cleanup.pending.tmp")
        try {
            temporary.writeText("crash-truncated marker")
            assertTrue("A truncated unpublished marker still makes recovery visible",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse("Recovery removes the empty journal", journal.exists())
            assertFalse("Recovery removes the repaired temporary marker", temporary.exists())
            assertFalse("Recovery removes the published marker after its durability barrier", marker.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))

            marker.writeText("GLAFIRA_RESTORE_MARKERLESS_CLEANUP_V1")
            temporary.writeText("GLAFIRA_RESTORE_MARKERLESS_CLEANUP_V1")
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse("The duplicate temporary marker is removed", temporary.exists())
            assertFalse("The authoritative marker is removed last", marker.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            marker.delete()
            temporary.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun markerlessRecoveryRetriesParentDirectorySyncAfterJournalWasDeleted() = runBlocking {
        val passphrase = disposablePassphrase()
        val coordinator = isolatedCoordinator()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            coordinator.prepareRollback(passphrase)
            assertTrue(File(journal, "restore.pending").delete())
            File(journal, "restore.pending.tmp").writeText("partial marker publication")
            fixtureRuntimeHooks.noBackupDirectorySyncCalls = 0
            fixtureRuntimeHooks.cleanupMarkerPresenceAtNoBackupDirectorySync.clear()
            fixtureRuntimeHooks.failNoBackupParentSyncOnCall = 2
            val firstRecoveryFailure = try {
                coordinator.recover(passphrase)
                null
            } catch (error: IOException) {
                error
            }
            assertTrue("The injected parent-directory fsync failure must be reported", firstRecoveryFailure != null)
            assertTrue(
                "The cleanup marker must be present at the first noBackupFilesDir parent fsync, before journal deletion",
                fixtureRuntimeHooks.cleanupMarkerPresenceAtNoBackupDirectorySync.firstOrNull() == true
            )
            assertFalse("Markerless cleanup removed the journal before its parent fsync failed", journal.exists())
            assertTrue("Independent cleanup marker keeps recovery pending after the journal disappears",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            fixtureRuntimeHooks.cleanupMarkerPresenceAtNoBackupDirectorySync.clear()
            coordinator.recover(passphrase)
            assertTrue(
                "The independent cleanup marker must still exist at the first parent-directory fsync on retry",
                fixtureRuntimeHooks.cleanupMarkerPresenceAtNoBackupDirectorySync.firstOrNull() == true
            )
            assertTrue("Retry re-attempts the parent-directory fsync",
                fixtureRuntimeHooks.noBackupDirectorySyncCalls >= 4)
            assertFalse("Recovery indicator is removed only after the retry barrier succeeds",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            fixtureRuntimeHooks.failNoBackupParentSyncOnce = false
            fixtureRuntimeHooks.failNoBackupParentSyncOnCall = 0
            check(!journal.exists() || journal.deleteRecursively())
            File(context.noBackupFilesDir, ".glafira-restore-cleanup.pending").delete()
            rollbackCipher.deleteKey()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun recoverCleansExactArtifactsFromInterruptedRollbackPreparation() = runBlocking {
        store.enqueue(task("must-survive-interrupted-prepare"))
        val passphrase = disposablePassphrase()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            isolatedCoordinator().prepareRollback(passphrase)
            store.enqueue(task("live-only-after-rollback-prepare"))
            val pending = File(journal, "restore.pending")
            assertTrue("prepareRollback publishes its marker only after the two rollback artifacts", pending.isFile)
            assertTrue(pending.delete())
            File(journal, "restore.pending.tmp").writeText("partial marker publication")
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))

            isolatedCoordinator().recover(passphrase)

            assertFalse("Only the known partial preparation artifacts are removed", journal.exists())
            assertFalse("The abandoned preparation key is removed", rollbackCipher.keyExists())
            assertEquals("must-survive-interrupted-prepare",
                store.getTask("must-survive-interrupted-prepare")?.taskId)
            assertEquals("live-only-after-rollback-prepare",
                store.getTask("live-only-after-rollback-prepare")?.taskId)
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            rollbackCipher.deleteKey()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun unmarkedJournalWithUnexpectedDataBlocksRestoreBeforeMutation() = runBlocking {
        store.enqueue(task("must-survive-unmarked-journal"))
        val passphrase = disposablePassphrase()
        val archive = isolatedCoordinator().create(passphrase)
        store.enqueue(task("live-only-after-archive"))
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            check(journal.mkdirs())
            val sentinel = File(journal, "must-survive-unmarked-journal")
            sentinel.writeText("unowned-recovery-evidence", Charsets.UTF_8)
            val failure = assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().restore(archive, passphrase) }
            }
            assertTrue(failure.message.orEmpty().contains("данные без маркера"))
            assertEquals("must-survive-unmarked-journal",
                store.getTask("must-survive-unmarked-journal")?.taskId)
            assertEquals("live-only-after-archive",
                store.getTask("live-only-after-archive")?.taskId)
            assertEquals("unowned-recovery-evidence", sentinel.readText(Charsets.UTF_8))
            assertFalse(File(journal, "restore.pending").exists())
        } finally {
            if (journal.exists()) check(journal.deleteRecursively())
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun authenticatedArchiveWithMalformedPortableCoreIsRejectedBeforeRollbackOrMutation() = runBlocking {
        store.enqueue(task("must-survive-invalid-snapshot"))
        val passphrase = disposablePassphrase()
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        snapshotDirectory.deleteRecursively()
        assertTrue(snapshotDirectory.mkdirs())
        val snapshot = File(snapshotDirectory, "core-portable-v2.json")
        val archive = try {
            snapshot.writeText("""{"format":"GLAFIRA_PORTABLE_CORE","version":2,"tables":{}}""")
            BackupArchive.create(context, passphrase)
        } finally {
            snapshotDirectory.deleteRecursively()
        }

        try {
            fixtureRuntimeHooks.prepareRollbackCalls = 0
            val failure = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { isolatedCoordinator().restore(archive, passphrase) }
            }
            assertEquals("Неполный набор таблиц Core.", failure.message)
            assertEquals("Malformed portable data must be rejected before rollback preparation",
                0, fixtureRuntimeHooks.prepareRollbackCalls)
            assertEquals("must-survive-invalid-snapshot",
                store.getTask("must-survive-invalid-snapshot")?.taskId)
            assertFalse("Malformed portable data is rejected before a rollback marker is published",
                File(context.noBackupFilesDir, "glafira-restore-journal/restore.pending").exists())
        } finally {
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun backupRestorePreservesProviderModelPreferencesWithoutTransferringCredentials() {
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val providersKey = "peer_consultation_providers_model_backup"
        val enabledKey = "peer_consultation_enabled_model_backup"
        val modelKey = "provider_model_${ProviderId.OPENAI.name}"
        val apiKey = "openai_api_key"
        val previous = preferences.all.filterKeys { it in setOf(providersKey, enabledKey, modelKey, apiKey) }
        val passphrase = disposablePassphrase()
        var archive: File? = null
        try {
            assertTrue(preferences.edit()
                .putString(providersKey, listOf(ProviderId.OPENAI, ProviderId.DEEPSEEK).joinToString(",") { it.name })
                .putBoolean(enabledKey, true)
                .putString(modelKey, "owner-selected-model-v2")
                .putString(apiKey, "source-secret-must-not-transfer")
                .commit())
            archive = BackupArchive.create(context, passphrase)
            assertTrue(preferences.edit()
                .putString(providersKey, ProviderId.GEMINI.name)
                .putBoolean(enabledKey, false)
                .putString(modelKey, "changed-after-backup")
                .putString(apiKey, "destination-secret-must-remain")
                .commit())

            BackupArchive.restore(context, archive!!, passphrase)

            assertEquals(listOf(ProviderId.OPENAI, ProviderId.DEEPSEEK).joinToString(",") { it.name },
                preferences.getString(providersKey, null))
            assertTrue(preferences.getBoolean(enabledKey, false))
            assertEquals("owner-selected-model-v2", loadProviderModel(context, ProviderId.OPENAI, "safe-default"))
            assertEquals("destination-secret-must-remain", preferences.getString(apiKey, null))
        } finally {
            archive?.delete()
            passphrase.fill('\u0000')
            val editor = preferences.edit()
            listOf(providersKey, enabledKey, modelKey, apiKey).forEach { editor.remove(it) }
            previous.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                }
            }
            assertTrue(editor.commit())
        }
    }

    @Test
    fun backupRestoreRejectsInvalidProviderModelAndLeavesUnknownOrCredentialSlotsLocal() {
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val modelKey = "provider_model_${ProviderId.OPENAI.name}"
        val unknownKey = "provider_model_NOT_A_PROVIDER"
        val apiKey = "openai_api_key"
        val keys = listOf(modelKey, unknownKey, apiKey)
        val previous = preferences.all.filterKeys { it in keys }
        val passphrase = disposablePassphrase()
        var archive: File? = null
        try {
            assertTrue(preferences.edit()
                .putString(modelKey, "invalid model\n")
                .putString(unknownKey, "source-unknown-model")
                .putString(apiKey, "source-secret-must-not-transfer")
                .commit())
            archive = BackupArchive.create(context, passphrase)
            assertTrue(preferences.edit()
                .putString(modelKey, "destination-model")
                .putString(unknownKey, "destination-unknown-model")
                .putString(apiKey, "destination-secret-must-remain")
                .commit())

            BackupArchive.restore(context, archive!!, passphrase)

            assertEquals("safe-default", loadProviderModel(context, ProviderId.OPENAI, "safe-default"))
            assertEquals("destination-unknown-model", preferences.getString(unknownKey, null))
            assertEquals("destination-secret-must-remain", preferences.getString(apiKey, null))
        } finally {
            archive?.delete()
            passphrase.fill('\u0000')
            val editor = preferences.edit()
            keys.forEach { editor.remove(it) }
            previous.forEach { (key, value) ->
                when (value) {
                    is String -> editor.putString(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                }
            }
            assertTrue(editor.commit())
        }
    }


    @Test
    fun portableRestoreOnCleanInstallationCreatesFreshCoreIdentity() = runBlocking {
        val suffix = UUID.randomUUID().toString().replace("-", "")
        val identityFile = File(context.noBackupFilesDir, "glafira_test_restore_identity_$suffix.properties")
        val keyAliasPrefix = "glafira.test.backup.restore.$suffix."
        val identityStore = AndroidCoreInstallationIdentityStore(context, identityFile, keyAliasPrefix)
        val sourceIdentity = identityStore.loadOrCreate()
        val passphrase = disposablePassphrase()
        val archive = isolatedCoordinator().create(passphrase)
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val sourceAlias = "$keyAliasPrefix${sourceIdentity.keyEpoch}"
            assertTrue(keyStore.containsAlias(sourceAlias))
            // Simulate a replacement installation without the source noBackup identity or private key.
            assertTrue(identityFile.delete())
            keyStore.deleteEntry(sourceAlias)

            restoreOwned(isolatedCoordinator(), archive, passphrase)

            val restored = identityStore.loadOrCreate()
            assertNotEquals(sourceIdentity.coreId, restored.coreId)
            assertNotEquals(sourceIdentity.publicKeyBase64, restored.publicKeyBase64)
            assertEquals(1L, restored.keyEpoch)
            assertTrue(identityFile.isFile)
            assertTrue(keyStore.containsAlias("$keyAliasPrefix${restored.keyEpoch}"))
        } finally {
            archive.delete()
            identityFile.delete()
            File(identityFile.parentFile, identityFile.name + ".tmp").delete()
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keyStore.aliases().toList().filter { it.startsWith(keyAliasPrefix) }.forEach(keyStore::deleteEntry)
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun rollbackJournalAndCacheNeverExposePlaintextMetadataCanary() = runBlocking<Unit> {
        val taskId = "rollback-journal-canary"
        val canary = "GLAFIRA_ROLLBACK_METADATA_CANARY_91C7"
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val journalOwner = File(journal, "test-owner")
        val owner = File(context.noBackupFilesDir, "glafira-rollback-canary-owner")
        val runId = testRunId
        val passphrase = disposablePassphrase()
        var ownsFixture = false
        var primaryFailure: Throwable? = null
        try {
            withFixtureLocks {
                run {
                    assertFalse("Refuse to overwrite an unowned rollback journal", journal.exists())
                    assertFalse("Refuse to overwrite an existing rollback key", rollbackKeyExists())
                    assertFalse("Refuse to overwrite an existing canary owner marker", owner.exists())
                    // The journal and key were absent under the exclusive maintenance gate.
                    store.enqueue(task(taskId))
                    store.writableDatabase.execSQL(
                        "UPDATE core_tasks SET last_error = ? WHERE task_id = ?",
                        arrayOf(canary, taskId)
                    )
                    store.writableDatabase.execSQL(
                        "UPDATE core_task_history SET reason = ? WHERE task_id = ?",
                        arrayOf(canary, taskId)
                    )
                    assertEquals(listOf(canary, canary), store.readableDatabase.rawQuery(
                        "SELECT last_error FROM core_tasks WHERE task_id = ? UNION ALL SELECT reason FROM core_task_history WHERE task_id = ?",
                        arrayOf(taskId, taskId)
                    ).use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    })
                    try {
                    writeRollbackOwnerMarker(runId)
                    owner.writeText(runId, Charsets.UTF_8)
                    ownsFixture = true
                        isolatedCoordinator().prepareRollback(passphrase)
                        journalOwner.writeText(runId, Charsets.UTF_8)
                    } catch (error: Exception) {
                        // Never manufacture an ownership record after a partial failure.
                        // Recovery must preserve the journal/key if ownership is ambiguous.
                        throw error
                    }
                    val journalFiles = journal.walkTopDown().filter { it.isFile && it != journalOwner }.toList()
                    assertTrue(
                        "Rollback journal must contain both encrypted snapshot artifacts, excluding its ownership marker",
                        journalFiles.map { it.name }.toSet().containsAll(setOf("database.db", "files.glb"))
                    )
                    val cacheFiles = context.cacheDir.walkTopDown().filter { it.isFile }.toList()
                    (journalFiles + cacheFiles).forEach { file ->
                        val contents = file.readBytes().toString(Charsets.ISO_8859_1)
                        assertFalse(
                            "Plaintext rollback metadata leaked into ${file.name}",
                            contents.contains(canary)
                        )
                    }
                    assertTrue(
                        "No decrypted rollback recovery temp may remain after prepareRollback",
                        context.cacheDir.listFiles { file ->
                            file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
                        }.orEmpty().isEmpty()
                    )
                }
            }
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            passphrase.fill('\u0000')
            if (ownsFixture) try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    withFixtureLocks {
                        if (owner.isFile && owner.readText(Charsets.UTF_8) == runId) {
                            if (journal.exists()) {
                                check(journalOwner.isFile && journalOwner.readText(Charsets.UTF_8) == runId) {
                                    "Refusing to delete a journal not proven to belong to this canary generation."
                                }
                                if (rollbackKeyExists()) deleteFixtureRollbackKey()
                                check(journal.deleteRecursively())
                            } else check(!rollbackKeyExists()) {
                                "Refusing to delete an installation rollback key without its owned journal."
                            }
                            clearRollbackOwnerMarker(runId)
                            check(!journalOwner.exists() || journalOwner.delete())
                            check(owner.delete())
                        }
                    }
                }
            } catch (cleanup: Throwable) {
                if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
            }
        }
    }
    @Test
    fun successfulRestoreDeletesInstallationLocalRollbackKey() = runBlocking {
        assertFalse("Refuse to overwrite an existing rollback key", rollbackKeyExists())
        store.enqueue(task("rollback-key-lifecycle"))
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        try {
            withOwnedRollbackKey {
                coordinator.restore(archive, passphrase)
                assertFalse("Rollback key must be deleted after the pending journal is cleared", rollbackKeyExists())
            }
        } finally {
            archive.delete()
            passphrase.fill('\u0000')
        }
    }
    @Test
    fun committedRestoreReportsCleanupPendingWhenJournalCleanupMustBeRetried() = runBlocking {
        store.enqueue(task("restore-cleanup-pending"))
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            withOwnedRollbackKey {
                // Fail both the initial cleanup and its immediate recovery retry. The
                // durable commit is already published, so restore must report cleanup pending
                // while preserving the journal for a later recovery pass.
                fixtureRuntimeHooks.failCommittedCleanupCount = 2
                val cleanupPending = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertTrue("The pending result retains the completed restore verification",
                    cleanupPending.verification.fileCount > 0)
                assertTrue("The pending result identifies committed cleanup",
                    cleanupPending.message.orEmpty().contains("Восстановление завершено"))
                assertTrue("Committed journal remains available for later cleanup", File(journal, "restore.committed").isFile)
                assertTrue("Rollback evidence remains while cleanup is pending", File(journal, "database.db").isFile)
                fixtureRuntimeHooks.failCommittedCleanupCount = 0
                isolatedCoordinator().recover(passphrase)
                assertFalse("A later recovery pass removes the committed journal", journal.exists())
                assertTrue("The selected archive's task remains restored", store.getTask("restore-cleanup-pending") != null)
            }
        } finally {
            fixtureRuntimeHooks.failCommittedCleanupCount = 0
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun v3RecoveryReentersAfterFreshCoordinatorConstruction() = run {
        runBlocking {
            val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
            val marker = File(journal, "restore.pending")
            val journalOwner = File(context.noBackupFilesDir, "v3-reentry-journal-owner")
            val rollbackDatabase = File(journal, "database.db")
            val rollbackArchive = File(journal, "files.glb")
            val owner = File(context.noBackupFilesDir, "glafira-v3-reentry-test-owner")
            val knownGood = File(context.filesDir, "v3-reentry-known-good.txt")
            val createdAfterMarker = File(context.filesDir, "v3-reentry-created-after-marker.txt")
            val runId = testRunId
                val passphrase = disposablePassphrase()
            var expectedTask: GlafiraTask? = null
            var ownsFixture = false
            var primaryFailure: Throwable? = null

            try {
                withFixtureLocks {
                    run {
                        if (owner.exists()) {
                            val previous = owner.readText(Charsets.UTF_8)
                            if (journal.exists()) {
                                check(journalOwner.isFile && journalOwner.readText(Charsets.UTF_8) == previous)
                                check(journal.deleteRecursively())
                                if (rollbackKeyExists()) deleteFixtureRollbackKey()
                            } else check(!rollbackKeyExists()) {
                                "Refusing to delete a rollback key without its owned journal."
                            }
                            check(!knownGood.exists() || knownGood.delete())
                            check(!createdAfterMarker.exists() || createdAfterMarker.delete())
                            check(!journalOwner.exists() || journalOwner.delete())
                            check(owner.delete())
                        }
                        assertFalse("Refuse to overwrite an unowned journal", journal.exists())
                        assertFalse("Refuse to overwrite an existing rollback key", rollbackKeyExists())
                        assertFalse("Known-good fixture must start absent", knownGood.exists())
                        assertFalse("Mutation fixture must start absent", createdAfterMarker.exists())
                        knownGood.writeText("known-good-before-marker", Charsets.UTF_8)
                        val task = task("known-good-before-marker")
                        store.enqueue(task)
                        expectedTask = checkNotNull(store.getTask(task.taskId))
                        writeRollbackOwnerMarker(runId)
                        owner.writeText(runId, Charsets.UTF_8)
                        ownsFixture = true
                        try {
                            isolatedCoordinator().prepareRollback(passphrase)
                            journalOwner.writeText(runId, Charsets.UTF_8)
                        } catch (error: Exception) {
                            // A partial prepareRollback is not proof that this fixture owns
                            // the installation-wide key. Leave ambiguous recovery state intact.
                            throw error
                        }
                        assertTrue("V3 marker must be durable before live-state mutation", marker.isFile)
                        assertEquals("GLAFIRA_RESTORE_ROLLBACK_V3", marker.readText(Charsets.UTF_8))
                        assertTrue(rollbackDatabase.isFile && rollbackDatabase.length() > 0L)
                        assertTrue(rollbackArchive.isFile && rollbackArchive.length() > 0L)
                    }
                }
                withFixtureLocks {
                    run {
                        store.enqueue(task("mutated-after-marker"))
                        assertTrue(store.transition(
                            "known-good-before-marker", setOf(GlafiraTaskState.QUEUED),
                            GlafiraTaskState.WAITING_FOR_OWNER, System.currentTimeMillis(), null,
                            "mutated-after-marker"
                        ))
                        knownGood.writeText("mutated-after-marker", Charsets.UTF_8)
                        createdAfterMarker.writeText("created-after-marker", Charsets.UTF_8)
                    }
                }
                // The injected fixture runtime has no authority over the application scheduler.
                check(journalOwner.isFile && journalOwner.readText(Charsets.UTF_8) == runId)
                withTimeout(MAINTENANCE_TIMEOUT_MILLIS) {
                    isolatedCoordinator().recover(passphrase)
                }
                assertEquals(expectedTask, store.getTask("known-good-before-marker"))
                assertNull(store.getTask("mutated-after-marker"))
                assertEquals("known-good-before-marker", knownGood.readText(Charsets.UTF_8))
                assertFalse("Files created after the marker must be removed", createdAfterMarker.exists())
                assertFalse("Successful recovery must clear the pending marker", marker.exists())
                assertFalse("Successful recovery must remove the rollback journal", journal.exists())
                assertFalse("Successful recovery must delete only this fixture's key", rollbackKeyExists())
                val remainingTemps = checkNotNull(context.cacheDir.listFiles { file ->
                    file.name.startsWith("glafira-rollback-recovery-") && file.name.endsWith(".tmp")
                })
                assertTrue("No decrypted rollback recovery temp may remain", remainingTemps.isEmpty())
                assertEquals("Rollback recovery must invoke the pause hook exactly once", 1, fixtureRuntimeHooks.pauseContexts.size)
                assertTrue("Rollback recovery must pass the fixture context by identity", fixtureRuntimeHooks.pauseContexts.single() === context)
                assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            } catch (error: Throwable) {
                primaryFailure = error
                throw error
            } finally {
                passphrase.fill('\u0000')
                if (ownsFixture) try {
                    withFixtureLocks {
                        run {
                            if (owner.isFile && owner.readText(Charsets.UTF_8) == runId) {
                                if (primaryFailure != null && (journal.exists() || rollbackKeyExists())) {
                                    throw IllegalStateException(
                                        "Preserving V3 fixture journal and key after a failed recovery assertion."
                                    )
                                }
                                if (journal.exists()) {
                                    check(journalOwner.isFile && journalOwner.readText(Charsets.UTF_8) == runId)
                                    if (rollbackKeyExists()) deleteFixtureRollbackKey()
                                    check(journal.deleteRecursively())
                                } else check(!rollbackKeyExists()) {
                                    "Refusing to delete an installation rollback key without its owned journal."
                                }
                                clearRollbackOwnerMarker(runId)
                                check(!knownGood.exists() || knownGood.delete())
                                check(!createdAfterMarker.exists() || createdAfterMarker.delete())
                                check(!journalOwner.exists() || journalOwner.delete())
                                check(owner.delete())
                            }
                        }
                    }
                } catch (cleanup: Throwable) {
                    if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
                }
            }
        }
    }

    @Test
    fun fixtureCipherUsesIndependentAliasesAndCannotDeleteOtherFixtureKeys() = runBlocking {
        withFixtureLocks {
            val suffix = testRunId.replace("-", "")
            val secondFixture = GlafiraRollbackSnapshotCipher("glafira_test_rollback_" + suffix + "_second")
            val thirdFixture = GlafiraRollbackSnapshotCipher("glafira_test_rollback_" + suffix + "_third")
            registerFixtureKeyAlias(secondFixture.keyAlias, testRunId)
            registerFixtureKeyAlias(thirdFixture.keyAlias, testRunId)
            val source = File(context.cacheDir, "alias-isolation-source.db")
            val firstEncrypted = File(context.cacheDir, "alias-isolation-first.enc")
            val secondEncrypted = File(context.cacheDir, "alias-isolation-second.enc")
            val thirdEncrypted = File(context.cacheDir, "alias-isolation-third.enc")
            try {
                source.writeText("fixture-alias-isolation")
                rollbackCipher.encrypt(source, firstEncrypted)
                secondFixture.encrypt(source, secondEncrypted)
                thirdFixture.encrypt(source, thirdEncrypted)
                assertTrue(rollbackCipher.keyExists())
                assertTrue(secondFixture.keyExists())
                assertTrue(thirdFixture.keyExists())
                assertNotEquals(rollbackCipher.keyAlias, secondFixture.keyAlias)
                assertNotEquals(rollbackCipher.keyAlias, thirdFixture.keyAlias)
                rollbackCipher.deleteKey()
                assertFalse(rollbackCipher.keyExists())
                assertTrue("Deleting the primary fixture key must preserve the second fixture key", secondFixture.keyExists())
                assertTrue("Deleting the primary fixture key must preserve the third fixture canary", thirdFixture.keyExists())
            } finally {
                source.delete()
                firstEncrypted.delete()
                secondEncrypted.delete()
                thirdEncrypted.delete()
                rollbackCipher.deleteKey()
                secondFixture.deleteKey()
                clearFixtureKeyAliasOwner(secondFixture.keyAlias, testRunId)
                thirdFixture.deleteKey()
                clearFixtureKeyAliasOwner(thirdFixture.keyAlias, testRunId)
            }
        }
    }

    @Test
    fun recoveryDetectsAndCleansOrphanedPlaintextRestoreReplacement() = runBlocking {
        val replacement = File(context.filesDir, "diagnostic-restore-fixture.restore-tmp")
        val passphrase = disposablePassphrase()
        try {
            BackupArchive.registerRestoreReplacementTemp(
                context,
                replacement.relativeTo(context.filesDir).invariantSeparatorsPath
            )
            replacement.writeText("partial decrypted replacement")
            assertTrue("An orphaned plaintext replacement must keep Core blocked",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse("Recovery removes the orphaned plaintext replacement", replacement.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            passphrase.fill(0.toChar())
            check(!replacement.exists() || replacement.delete())
        }
    }

    @Test
    fun recoveryRejectsCommittedJournalSymlinkWithoutTouchingTargetArtifacts() = runBlocking {
        val runId = testRunId
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val target = File(context.cacheDir, "committed-journal-target-$runId").apply { check(mkdir()) }
        val committed = File(target, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(target, "database.db").apply { writeText("must-survive") }
        val archive = File(target, "files.glb").apply { writeText("must-survive-too") }
        val passphrase = disposablePassphrase()
        try {
            Files.createSymbolicLink(journal.toPath(), target.toPath())
            val failure = assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue("Recovery must stop at the explicit journal symlink guard",
                failure.message.orEmpty().contains("символическая ссылка"))
            assertTrue("Committed marker in the symlink target is preserved", committed.isFile)
            assertEquals("must-survive", database.readText())
            assertEquals("must-survive-too", archive.readText())
        } finally {
            if (Files.isSymbolicLink(journal.toPath())) Files.delete(journal.toPath())
            check(target.deleteRecursively())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedCleanupFsyncsFilesDirectoryOnlyOnceAcrossRecoveryRetry() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V3") }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(journal, "database.db").apply { writeText("encrypted-fixture-placeholder") }
        val archive = File(journal, "files.glb").apply { writeText("encrypted-fixture-placeholder") }
        File(journal, "rollback-key-alias").writeText(rollbackCipher.keyAlias)
        val passphrase = disposablePassphrase()
        try {
            fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls = 0
            fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls = 0
            fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce = true
            val failure = assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertEquals("Injected fsync failure must be the observed error",
                "injected plaintext snapshot parent-directory fsync failure", failure.message)
            assertEquals(1, fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls)
            assertEquals(0, fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls)
            assertTrue(committed.exists() && database.exists() && archive.exists())

            isolatedCoordinator().recover(passphrase)
            assertEquals("Retry must complete one filesDir fsync", 1,
                fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls)
            assertEquals("Recovery must not repeat snapshot cleanup after journal cleanup", 2,
                fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls)
            assertFalse(pending.exists())
            assertFalse(committed.exists())
            assertFalse(database.exists())
            assertFalse(archive.exists())
            assertFalse(journal.exists())
        } finally {
            fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce = false
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedJournalCleanupCanBeReenteredWithoutRollbackKey() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V3") }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(journal, "database.db").apply { writeText("encrypted-fixture-placeholder") }
        val archive = File(journal, "files.glb").apply { writeText("encrypted-fixture-placeholder") }
        File(journal, "rollback-key-alias").writeText(rollbackCipher.keyAlias)
        val plaintextSnapshot = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        val plaintextExport = File(plaintextSnapshot, "core-portable-v2.json").apply {
            writeText("fixture-only plaintext task/result data")
        }
        val passphrase = disposablePassphrase()
        try {
            fixtureRuntimeHooks.failCommittedCleanupOnce = true
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue("Committed marker is preserved after interrupted cleanup", committed.exists())
            assertTrue("Pending marker is retained until cleanup completes", pending.exists())
            assertTrue("Rollback database is retained while cleanup is interrupted", database.exists())
            assertTrue("Rollback archive is retained while cleanup is interrupted", archive.exists())
            assertTrue("Plaintext export remains until committed cleanup can run", plaintextExport.exists())

            isolatedCoordinator().recover(passphrase)
            assertFalse("Crash-left plaintext export is removed during committed recovery", plaintextExport.exists())
            assertFalse("Plaintext export directory is removed", plaintextSnapshot.exists())
            assertFalse(pending.exists())
            assertFalse(committed.exists())
            assertFalse(database.exists())
            assertFalse(archive.exists())
            assertFalse(journal.exists())
            assertFalse(rollbackCipher.keyExists())
        } finally {
            passphrase.fill(0.toChar())
            // If recovery did not remove the committed marker, retain the complete fixture evidence.
            if (!committed.exists() && journal.exists()) check(journal.deleteRecursively())
        }
    }

    @Test
    fun restoreRemovesKnownPlaintextExportButPreservesUnexpectedStagingData() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = disposablePassphrase()
        val archive = coordinator.create(passphrase)
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        val plaintextExport = File(snapshotDirectory, "core-portable-v2.json")
        val unexpected = File(snapshotDirectory, "unexpected-canary.bin")
        var selectedArchiveCleanupCallbackInvoked = false
        var exportWasAbsentAtSelectedArchiveCleanup = false
        try {
            store.enqueue(task("created-after-backup"))
            fixtureRuntimeHooks.beforeCommittedCleanupAction = {
                check(snapshotDirectory.isDirectory)
                unexpected.writeText("preserve-this-unexpected-data")
            }
            fixtureRuntimeHooks.beforeSelectedArchiveCleanupAction = {
                selectedArchiveCleanupCallbackInvoked = true
                exportWasAbsentAtSelectedArchiveCleanup = !plaintextExport.exists()
            }

            val cleanupPending = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            assertTrue("Committed cleanup retains the restore verification",
                cleanupPending.verification.fileCount > 0)
            assertTrue("The selected-archive cleanup callback must execute",
                selectedArchiveCleanupCallbackInvoked)
            assertTrue(
                "The callback must observe the known plaintext export already removed by the restore catch path",
                exportWasAbsentAtSelectedArchiveCleanup
            )
            assertFalse("Committed cleanup must remove the known plaintext export", plaintextExport.exists())
            assertTrue("Restore-finally cleanup must preserve unexpected staging data", unexpected.isFile)
            assertEquals("preserve-this-unexpected-data", unexpected.readText(Charsets.UTF_8))
            assertTrue("The staging directory remains while unexpected data is present", snapshotDirectory.isDirectory)
            assertTrue(
                "Committed recovery evidence remains while staging cleanup is pending",
                File(context.noBackupFilesDir, "glafira-restore-journal/restore.committed").isFile
            )
            assertNull("Restore must still apply the selected archive", store.getTask("created-after-backup"))

            check(unexpected.delete())
            coordinator.recover(passphrase)

            assertFalse("Empty staging directory is removed after recovery", snapshotDirectory.exists())
            assertFalse(
                "Committed journal is removed after unexpected data is cleared",
                File(context.noBackupFilesDir, "glafira-restore-journal").exists()
            )
        } finally {
            fixtureRuntimeHooks.beforeCommittedCleanupAction = null
            fixtureRuntimeHooks.beforeSelectedArchiveCleanupAction = null
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }


    @Test
    fun interruptedCommittedMarkerTempIsReplacedBeforeCommit() = runBlocking {
        val passphrase = disposablePassphrase()
        val coordinator = isolatedCoordinator()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            coordinator.prepareRollback(passphrase)
            val partial = File(journal, "restore.committed.tmp")
            partial.writeText("partial committed marker")
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))

            coordinator.recover(passphrase)

            assertFalse("Recovery completes after replacing only the owned partial marker", journal.exists())
            assertFalse("The authenticated rollback key is reclaimed after commit cleanup", rollbackCipher.keyExists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            if (rollbackCipher.keyExists()) rollbackCipher.deleteKey()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedCleanupPreservesRollbackEvidenceWhenJournalHasUnexpectedSibling() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V2") }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(journal, "database.db").apply { writeText("rollback-database-evidence") }
        val archive = File(journal, "files.glb").apply { writeText("rollback-archive-evidence") }
        val unexpected = File(journal, "operator-evidence.txt").apply { writeText("must-survive") }
        val passphrase = disposablePassphrase()
        try {
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue(pending.isFile)
            assertTrue(committed.isFile)
            assertTrue("Unknown journal evidence must be preserved", unexpected.isFile)
            assertEquals("rollback-database-evidence", database.readText())
            assertEquals("rollback-archive-evidence", archive.readText())
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedCleanupPreservesRollbackKeyUntilPlaintextStagingIsSafe() = runBlocking {
        val passphrase = disposablePassphrase()
        val coordinator = isolatedCoordinator()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val snapshot = File(context.filesDir, ".glafira-core-snapshot")
        val export = File(snapshot, "core-portable-v2.json")
        val unexpected = File(snapshot, "operator-canary.bin")
        try {
            coordinator.prepareRollback(passphrase)
            File(journal, "restore.committed").writeText("GLAFIRA_RESTORE_COMMITTED_V1")
            check(snapshot.mkdirs())
            export.writeText("known plaintext export")
            unexpected.writeText("preserve until reviewed")

            assertThrows(IOException::class.java) {
                runBlocking { coordinator.recover(passphrase) }
            }

            assertTrue("Rollback key remains usable while unexpected plaintext staging blocks cleanup",
                rollbackCipher.keyExists())
            assertTrue("Encrypted rollback database remains available", File(journal, "database.db").isFile)
            assertTrue("Encrypted rollback archive remains available", File(journal, "files.glb").isFile)
            assertFalse("Known plaintext export is removed while unknown staging data is preserved", export.exists())
            assertTrue(unexpected.isFile)

            assertTrue(unexpected.delete())
            assertFalse("Known plaintext export was already removed by recovery", export.exists())
            assertTrue(snapshot.delete())
            coordinator.recover(passphrase)

            assertFalse("Key is deleted only after staging cleanup succeeds", rollbackCipher.keyExists())
            assertFalse(journal.exists())
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            check(!snapshot.exists() || snapshot.deleteRecursively())
            if (rollbackCipher.keyExists()) rollbackCipher.deleteKey()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedCleanupRemovesLeftoverAliasMetadataWithoutDeletingAnotherKey() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(journal, "database.db").apply { writeText("already-cleaned-rollback-database") }
        val archive = File(journal, "files.glb").apply { writeText("already-cleaned-rollback-archive") }
        val unrelatedCipher = GlafiraRollbackSnapshotCipher("glafira_test_unrelated_$testRunId")
        val source = File(context.cacheDir, "unrelated-key-source-$testRunId.tmp").apply { writeText("unrelated key canary") }
        val encrypted = File(context.cacheDir, "unrelated-key-source-$testRunId.enc")
        unrelatedCipher.encrypt(source, encrypted)
        val alias = File(journal, "rollback-key-alias").apply { writeText(unrelatedCipher.keyAlias) }
        val passphrase = disposablePassphrase()
        try {
            isolatedCoordinator().recover(passphrase)
            assertFalse("Committed cleanup retry removes leftover alias metadata", alias.exists())
            assertTrue("A metadata-only alias must never authorize deleting an unrelated Keystore key",
                unrelatedCipher.keyExists())
            assertFalse(committed.exists() || database.exists() || archive.exists() || journal.exists())
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            unrelatedCipher.deleteKey()
            source.delete()
            encrypted.delete()
            passphrase.fill(0.toChar())
        }
    }


    @Test
    fun committedRecoveryRemovesKnownExportAndPreservesUnknownStagingData() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V2") }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(journal, "database.db").apply { writeText("rollback-database-evidence") }
        val archive = File(journal, "files.glb").apply { writeText("rollback-archive-evidence") }
        val snapshot = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        val export = File(snapshot, "core-portable-v2.json").apply { writeText("known plaintext export") }
        val unexpected = File(snapshot, "operator-canary.bin").apply { writeText("must-survive") }
        val passphrase = disposablePassphrase()
        try {
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertFalse("Standalone recovery removes the known plaintext export even when unknown siblings remain", export.exists())
            assertTrue("Unknown staging data is preserved for inspection", unexpected.isFile)
            assertTrue(pending.isFile && committed.isFile && database.isFile && archive.isFile)
        } finally {
            check(!journal.exists() || journal.deleteRecursively())
            check(!snapshot.exists() || snapshot.deleteRecursively())
            passphrase.fill(0.toChar())
        }
    }

    private fun disposablePassphrase(): CharArray =
        "GLAFIRA-${UUID.randomUUID()}-${UUID.randomUUID()}".toCharArray()

    companion object {
        private const val MAINTENANCE_TIMEOUT_MILLIS = 10_000L
        private val FIXTURE_LIFETIME_PROCESS_LOCK = java.util.concurrent.locks.ReentrantLock(true)
    }
}
