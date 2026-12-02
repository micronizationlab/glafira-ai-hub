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
import java.nio.file.Files
import java.nio.file.LinkOption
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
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
    private var createdFixtureRoot = false
    private var createdFixtureStagingRoot = false
    private lateinit var fixtureStagingRoot: File
    private lateinit var testRunId: String
    private var fixtureLifetimeFile: RandomAccessFile? = null
    private var fixtureLifetimeFileLock: java.nio.channels.FileLock? = null
    private inner class FixtureBackupRuntimeHooks : GlafiraBackupRuntimeHooks {
        var failCommittedCleanupOnce = false
        var beforeRollbackJournalReservation: (() -> Unit)? = null
        var failCommittedCleanupCount = 0
        var failParentDirectorySyncOnce = false
        var failCommittedJournalDirectoryDeleteCount = 0
        var pauseCount = 0
        var failPauseForRestoreCount = 0
        var failPlaintextSnapshotDirectorySyncOnce = false
        var armPlaintextSnapshotDirectorySyncOnLastPauseFailure = false
        var plaintextSnapshotAbsentAtParentDirectorySyncFailure = false
        var failJournalDirectorySyncAfterSnapshotCleanupCount = 0
        var journalDirectorySyncCalls = 0
        var plaintextSnapshotDirectorySyncCalls = 0
        var plaintextSnapshotDirectorySyncCompletedCalls = 0
        override suspend fun <T> withPaused(block: () -> T): T {
            pauseCount++
            return block()
        }
        val pauseContexts = mutableListOf<Context>()
        override fun pauseForRestore(context: Context) {
            pauseContexts += context
            if (failPauseForRestoreCount > 0) {
                failPauseForRestoreCount--
                if (failPauseForRestoreCount == 0 && armPlaintextSnapshotDirectorySyncOnLastPauseFailure) {
                    armPlaintextSnapshotDirectorySyncOnLastPauseFailure = false
                    failPlaintextSnapshotDirectorySyncOnce = true
                }
                throw IOException("injected pause failure after restore")
            }
        }
        override fun beforeRollbackJournalReservation() {
            beforeRollbackJournalReservation?.invoke()
        }
        override fun beforeCommittedJournalCleanup() {
            if (failCommittedCleanupOnce || failCommittedCleanupCount > 0) {
                failCommittedCleanupOnce = false
                if (failCommittedCleanupCount > 0) failCommittedCleanupCount--
                throw IOException("injected interruption before committed journal cleanup")
            }
        }
        override fun beforeCommittedJournalDirectoryDelete() {
            if (failCommittedJournalDirectoryDeleteCount > 0) {
                failCommittedJournalDirectoryDeleteCount--
                throw IOException("injected committed journal directory deletion failure")
            }
        }
        override fun beforeDirectorySync(directory: File) {
            if (directory.absoluteFile == context.noBackupFilesDir.absoluteFile && failParentDirectorySyncOnce) {
                failParentDirectorySyncOnce = false
                throw IOException("injected parent directory fsync failure after markerless cleanup")
            }
            val journalDirectory = File(context.noBackupFilesDir, "glafira-restore-journal").absoluteFile
            if (directory.absoluteFile == journalDirectory) {
                journalDirectorySyncCalls++
                if (plaintextSnapshotDirectorySyncCompletedCalls > 0 &&
                    failJournalDirectorySyncAfterSnapshotCleanupCount > 0
                ) {
                    failJournalDirectorySyncAfterSnapshotCleanupCount--
                    throw IOException("injected journal fsync failure after portable snapshot cleanup")
                }
            }
        }
        override fun beforePortableSnapshotParentDirectorySync(directory: File) {
            if (directory.absoluteFile == context.filesDir.absoluteFile) {
                plaintextSnapshotDirectorySyncCalls++
                if (failPlaintextSnapshotDirectorySyncOnce) {
                    plaintextSnapshotAbsentAtParentDirectorySyncFailure =
                        !File(context.filesDir, ".glafira-core-snapshot").exists()
                    failPlaintextSnapshotDirectorySyncOnce = false
                    throw IOException("injected plaintext snapshot parent-directory fsync failure")
                }
            }
        }
        override fun afterPortableSnapshotParentDirectorySync(directory: File) {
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
            testRunId = UUID.randomUUID().toString()
            fixtureRuntimeHooks.pauseContexts.clear()
            fixtureRuntimeHooks.pauseCount = 0
            fixtureRuntimeHooks.failPauseForRestoreCount = 0
            fixtureRuntimeHooks.failPlaintextSnapshotDirectorySyncOnce = false
            fixtureRuntimeHooks.beforeRollbackJournalReservation = null
            val aliasSuffix = testRunId.replace("-", "")
            rollbackCipher = GlafiraRollbackSnapshotCipher("glafira_test_rollback_$aliasSuffix")
            check(rollbackCipher.keyAlias != GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS)
            fixtureStagingRoot = File(appContext.cacheDir, ".glafira-backup-test-staging-$testRunId")
            check(fixtureStagingRoot.mkdir()) { "Could not exclusively create backup fixture staging root." }
            createdFixtureStagingRoot = true
            writeFixtureRootOwnerMarker(testRunId, fixtureStagingRoot, rollbackCipher.keyAlias)
            testRoot = File(appContext.cacheDir, "glafira-backup-test-$testRunId")
            check(!testRoot.exists() && !Files.isSymbolicLink(testRoot.toPath())) {
                "Refusing to replace an existing backup fixture root."
            }
            check(fixtureStagingRoot.renameTo(testRoot)) { "Could not atomically publish the owned backup fixture directory." }
            createdFixtureStagingRoot = false
            createdFixtureRoot = true
            syncMarkerDirectory(appContext.cacheDir)
            ownsFixture = true
            context = IsolatedBackupTestContext(appContext, testRoot)
            registerFixtureKeyAlias(rollbackCipher.keyAlias, testRunId)
            store = GlafiraTaskStore(context)
            assertEquals(File(testRoot, "databases/glafira_core_tasks.db").absolutePath, store.writableDatabase.path)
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
                if (::testRoot.isInitialized && (testRoot.exists() || Files.isSymbolicLink(testRoot.toPath()))) {
                    check(!Files.isSymbolicLink(testRoot.toPath())) {
                        "Preserving fixture root because it was replaced by a symbolic link."
                    }
                    val installationMarker = rollbackOwnerMarker()
                    val fixtureJournal = File(testRoot, "no-backup/glafira-restore-journal")
                    check(!installationMarker.exists() && !fixtureJournal.exists()) {
                        "Preserving fixture root because rollback ownership/recovery evidence remains."
                    }
                    checkFixtureRootOwnership(testRunId, testRoot)
                    rollbackCipher.deleteKey()
                    deleteTreeWithoutFollowingLinks(testRoot.toPath())
                    syncMarkerDirectory(checkNotNull(testRoot.parentFile))
                    clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, testRunId)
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
        override fun getApplicationInfo(): android.content.pm.ApplicationInfo =
            android.content.pm.ApplicationInfo(super.getApplicationInfo()).apply {
                dataDir = root.absolutePath
            }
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

    private fun rollbackOwnerMarker(): File =
        File(context.noBackupFilesDir, "glafira-backup-instrumentation-owner")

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

    private fun writeRollbackOwnerMarker(runId: String, beforePublish: (File) -> Unit = {}) {
        val marker = rollbackOwnerMarker()
        val parent = checkNotNull(marker.parentFile)
        check(Files.notExists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "A previous test-owned rollback operation must be recovered first."
        }
        val temporary = File(parent, ".${marker.name}.$runId.${UUID.randomUUID()}.tmp")
        check(temporary.createNewFile()) { "Could not exclusively create temporary rollback owner marker." }
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write(runId.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            // Fault injection runs only after the complete temporary record is synced.
            beforePublish(temporary)
            // createLink is an atomic no-replace publication on the same filesystem.
            Files.createLink(marker.toPath(), temporary.toPath())
            check(temporary.delete()) { "Could not remove temporary rollback owner marker." }
            syncMarkerDirectory(parent)
        } catch (error: Throwable) {
            try {
                if (temporary.exists()) {
                    check(temporary.delete()) { "Could not remove failed temporary owner marker." }
                    syncMarkerDirectory(parent)
                }
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            }
            throw error
        }
    }

    private fun clearRollbackOwnerMarker(runId: String) {
        val marker = rollbackOwnerMarker()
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
        if (::rollbackCipher.isInitialized && rollbackCipher.keyExists()) rollbackCipher.deleteKey()
        if (::rollbackCipher.isInitialized) clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, runId)
        syncMarkerDirectory(appContext.cacheDir)
    }

    private fun fixtureRootOwnerMarker(root: File): File = File(root, "fixture.owner")

    private fun writeFixtureRootOwnerMarker(
        runId: String,
        root: File,
        alias: String,
        beforePublish: (File) -> Unit = {}
    ) {
        val marker = fixtureRootOwnerMarker(root)
        check(Files.notExists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "Fixture root ownership marker already exists."
        }
        val temporary = File(root, ".fixture.owner.$runId.${UUID.randomUUID()}.tmp")
        check(temporary.createNewFile()) { "Could not exclusively create temporary fixture owner marker." }
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write("$runId\n$alias".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            beforePublish(temporary)
            Files.createLink(marker.toPath(), temporary.toPath())
            check(temporary.delete()) { "Could not remove temporary fixture owner marker." }
            syncMarkerDirectory(root)
        } catch (error: Throwable) {
            if (temporary.exists()) {
                try {
                    check(temporary.delete()) { "Could not remove failed temporary fixture owner marker." }
                    syncMarkerDirectory(root)
                } catch (cleanup: Throwable) {
                    error.addSuppressed(cleanup)
                }
            }
            throw error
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

    private fun registerFixtureKeyAlias(
        alias: String,
        runId: String,
        beforePublish: (File) -> Unit = {}
    ) {
        val expected = "glafira_test_rollback_" + runId.replace("-", "")
        require(alias == expected || alias == expected + "_second" || alias == expected + "_third") {
            "Only this run's uniquely scoped fixture aliases may be registered."
        }
        val marker = fixtureKeyOwnerMarker(alias, runId)
        check(!marker.exists()) { "Fixture key ownership marker already exists." }
        val temporary = File(
            checkNotNull(marker.parentFile),
            ".${marker.name}.${UUID.randomUUID()}.tmp"
        )
        try {
            FileOutputStream(temporary, false).use {
                it.write(alias.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            beforePublish(temporary)
            Files.createLink(marker.toPath(), temporary.toPath())
            check(temporary.delete()) { "Could not remove temporary fixture key ownership marker." }
            // If this fsync fails, retain the complete published marker: the alias is unique
            // to this run and a later setup can safely reclaim it, even after process death.
            syncMarkerDirectory(checkNotNull(marker.parentFile))
        } catch (error: Throwable) {
            if (temporary.exists()) temporary.delete()
            throw error
        }
    }

    private fun clearFixtureKeyAliasOwner(
        alias: String,
        runId: String,
        markerLookup: (String, String) -> File = ::fixtureKeyOwnerMarker
    ) {
        val marker = markerLookup(alias, runId)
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
        }.orEmpty().forEach { marker ->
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
                    rootOwner.readText(Charsets.UTF_8) != "$runId\n$expectedAlias"
                ) return@forEach
                val rollbackDirectory = File(root, "no-backup")
                val publishedRollbackMarker = File(rollbackDirectory, "glafira-backup-instrumentation-owner")
                val journal = File(rollbackDirectory, "glafira-restore-journal")
                if (Files.exists(publishedRollbackMarker.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
                ) return@forEach
                val rollbackTemporaryPattern = Regex(
                    """\.glafira-backup-instrumentation-owner\.$runId\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.tmp"""
                )
                val rollbackTemporaries = rollbackDirectory.listFiles { file ->
                    file.name.startsWith(".glafira-backup-instrumentation-owner.") &&
                        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                }.orEmpty()
                if (rollbackTemporaries.isNotEmpty()) {
                    val exactTemporary = rollbackTemporaries.singleOrNull()
                    if (exactTemporary == null ||
                        !rollbackTemporaryPattern.matches(exactTemporary.name) ||
                        exactTemporary.readText(Charsets.UTF_8) != runId
                    ) return@forEach
                }
            }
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
            val rollbackDirectory = File(root, "no-backup")
            val publishedRollbackMarker = File(rollbackDirectory, "glafira-backup-instrumentation-owner")
            val rollbackJournal = File(rollbackDirectory, "glafira-restore-journal")
            if (Files.exists(publishedRollbackMarker.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.exists(rollbackJournal.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return@forEach
            if (!owner.exists()) {
                val temporaryOwnerPattern = Regex(
                    """\.fixture\.owner\.$runId\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.tmp"""
                )
                val temporaryOwners = root.listFiles { file ->
                    temporaryOwnerPattern.matches(file.name) &&
                        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
                }.orEmpty()
                val temporaryOwner = temporaryOwners.singleOrNull()
                if (temporaryOwner != null &&
                    temporaryOwner.readText(Charsets.UTF_8) == "$runId\n$alias" &&
                    root.listFiles().orEmpty().all { it == temporaryOwner }
                ) {
                    GlafiraRollbackSnapshotCipher(alias).deleteKey()
                    deleteTreeWithoutFollowingLinks(root.toPath())
                    syncMarkerDirectory(appContext.cacheDir)
                    val aliasMarker = fixtureKeyOwnerMarker(alias, runId)
                    if (aliasMarker.isFile && aliasMarker.readText(Charsets.UTF_8) == alias) {
                        check(aliasMarker.delete()) { "Could not remove alias marker for interrupted fixture root." }
                        syncMarkerDirectory(ownerDirectory)
                    }
                }
                return@forEach
            }
            if (!owner.isFile || Files.isSymbolicLink(owner.toPath()) ||
                owner.readText(Charsets.UTF_8) != "$runId\n$alias"
            ) return@forEach
            val rollbackTemporaryPattern = Regex(
                """\.glafira-backup-instrumentation-owner\.$runId\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.tmp"""
            )
            val rollbackTemporaries = rollbackDirectory.listFiles { file ->
                rollbackTemporaryPattern.matches(file.name) &&
                    Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
            }.orEmpty()
            val rollbackTemporary = rollbackTemporaries.singleOrNull()
            if (rollbackTemporary != null && rollbackTemporary.readText(Charsets.UTF_8) != runId) {
                return@forEach
            }
            // A temporary rollback-owner record is unpublished; the complete fixture
            // owner record plus absent published marker/journal authorizes exact cleanup.
            GlafiraRollbackSnapshotCipher(alias).deleteKey()
            deleteTreeWithoutFollowingLinks(root.toPath())
            syncMarkerDirectory(appContext.cacheDir)
                }
                return@forEach
            }
            if (!owner.isFile || Files.isSymbolicLink(owner.toPath()) ||
                owner.readText(Charsets.UTF_8) != "$runId\n$alias"
            ) return@forEach
            if (File(root, "no-backup/glafira-restore-journal").exists()) return@forEach
            GlafiraRollbackSnapshotCipher(alias).deleteKey()
            deleteTreeWithoutFollowingLinks(root.toPath())
            syncMarkerDirectory(appContext.cacheDir)
        }
    }

    @Test
    fun failedExclusiveMkdirNeverDeletesPreexistingFixtureLookingDirectory() {
        val runId = UUID.randomUUID().toString()
        val existing = File(appContext.cacheDir, "glafira-backup-test-" + runId)
        assertTrue(existing.mkdir())
        val canary = File(existing, "unowned.txt").apply { writeText("must-survive") }
        try {
            // This is the exact failure path when mkdir() returns false: the setup did not
            // create the directory, so its cleanup helper must be a no-op.
            cleanupUnclaimedFixtureRoot(existing, createdByThisSetup = false, runId = runId)
            assertTrue("Pre-existing fixture-looking directory is preserved", canary.isFile)
        } finally {
            existing.deleteRecursively()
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
                            val marker = rollbackOwnerMarker()
                            if (marker.isFile && marker.readText(Charsets.UTF_8) == runId) {
                                val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
                                val journalOwner = File(journal, "test-owner")
                                                    if (primaryFailure != null && (journal.exists() || rollbackKeyExists())) {
                                    throw IllegalStateException(
                                        "Preserving fixture root, journal and fixture key after a failed test."
                                    )
                                }
                                if (journal.exists()) {
                                    check(journalOwner.isFile && journalOwner.readText(Charsets.UTF_8) == runId) {
                                        "Refusing to claim or delete a rollback journal without matching fixture ownership."
                                    }
                                    // Keep the ownership journal until Keystore deletion succeeds.
                                    if (rollbackKeyExists()) deleteFixtureRollbackKey()
                                    check(journal.deleteRecursively()) { "Could not remove test-owned rollback journal." }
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
    fun activePortableBackupSnapshotDoesNotLookLikeInterruptedRecovery() {
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        check(snapshotDirectory.mkdir())
        assertTrue("An unowned snapshot must fail closed",
            GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
        assertThrows(IllegalStateException::class.java) {
            GlafiraBackupRecoveryStatus.beginPortableSnapshot(context)
        }
        assertTrue("An existing unowned snapshot cannot be exempted by pathname",
            GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
        check(snapshotDirectory.delete())

        val activeKey = GlafiraBackupRecoveryStatus.beginPortableSnapshot(context)
        val movedDirectory = File(context.filesDir, ".glafira-core-snapshot-owned-$testRunId")
        try {
            assertTrue("The backup operation exclusively creates its own directory", snapshotDirectory.isDirectory)
            assertFalse("Only the exact directory instance owned by this live backup may be exempt",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
            Files.move(snapshotDirectory.toPath(), movedDirectory.toPath())
            Files.createDirectory(snapshotDirectory.toPath())
            assertTrue("A replacement directory at the same pathname is not the owned instance",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
        } finally {
            GlafiraBackupRecoveryStatus.endPortableSnapshot(activeKey)
            if (Files.exists(snapshotDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                check(Files.deleteIfExists(snapshotDirectory.toPath()))
            }
            if (Files.exists(movedDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                check(Files.deleteIfExists(movedDirectory.toPath()))
            }
        }
        assertFalse("After both unowned and owned directory entries are removed no recovery remains",
            GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
    }

    @Test
    fun persistedParentDirectorySyncMarkerBlocksDispatchUntilRecoverySyncsIt() = runBlocking {
        val marker = File(context.noBackupFilesDir, ".glafira-restore-parent-sync.pending")
        val passphrase = "parent-sync-recovery-$testRunId".toCharArray()
        try {
            marker.writeText("GLAFIRA_PARENT_SYNC_PENDING_V1", Charsets.UTF_8)
            assertTrue("A persisted parent-sync marker must block dispatch after process-local state is absent",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse("Recovery must durably clear the marker only after syncing its parent",
                marker.exists())
            assertFalse("A completed parent sync must release the recovery gate",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
        } finally {
            passphrase.fill(0.toChar())
            if (marker.exists()) check(marker.delete())
        }
    }

    @Test
    fun pendingDeliveryAndReplayRemainUnclaimedWhileRecoveryIsPending() = runBlocking {
        val queue = PendingMessageStore(context.filesDir)
        val pending = PendingMessage(
            projectId = "backup-project",
            agentName = "ГЛАФИРА",
            text = "must remain queued while recovery is pending",
            time = "12:00"
        )
        queue.add(pending)
        val readyResult = PendingMessage(
            projectId = "backup-project",
            agentName = "ГЛАФИРА",
            text = "saved request",
            time = "12:01",
            state = PendingDeliveryState.RESULT_READY,
            result = "saved result must not be delivered during recovery"
        )
        queue.add(readyResult)
        assertFalse(
            "The durable queue must reject a second outstanding request for the same chat",
            queue.addIfNoOutstanding(
                PendingMessage("backup-project", "ГЛАФИРА", "racing retry", "12:02")
            )
        )
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val committed = File(journal, "restore.committed").apply {
            writeText("GLAFIRA_RESTORE_COMMITTED_V1", Charsets.UTF_8)
        }
        var claimAttempts = 0
        try {
            executePendingMessage(
                context,
                pending,
                "test prompt",
                networkCheckPassed = true,
                claimPending = { _, _ ->
                    claimAttempts += 1
                    null
                }
            )
            assertEquals("The fresh-delivery recovery guard must run before the claim boundary", 0, claimAttempts)
            replayPendingMessages(context)
            val unchanged = queue.all().single { it.id == pending.id }
            assertEquals(PendingDeliveryState.QUEUED, unchanged.state)
            assertEquals("Recovery gating must happen before claiming the outbox item", 0, unchanged.attempts)
            assertNull(unchanged.result)
            val unchangedResult = queue.all().single { it.id == readyResult.id }
            assertEquals(
                "Replay must not deliver a saved result through the RESULT_READY branch",
                PendingDeliveryState.RESULT_READY,
                unchangedResult.state
            )
            assertEquals("saved result must not be delivered during recovery", unchangedResult.result)
            assertTrue(committed.isFile)
        } finally {
            if (journal.exists()) check(journal.deleteRecursively())
        }
    }

    @Test
    fun markerlessJournalParentSyncFailureKeepsRecoveryBlockedUntilRetry() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val passphrase = "markerless-sync-retry-$testRunId".toCharArray()
        try {
            fixtureRuntimeHooks.failParentDirectorySyncOnce = true
            val failure = runCatching { isolatedCoordinator().recover(passphrase) }.exceptionOrNull()
            assertTrue("The injected parent fsync failure must reach the caller: $failure", failure is IOException)
            assertFalse("The empty journal directory was removed before its parent sync failed", journal.exists())
            assertTrue("Dispatch remains blocked while the parent sync is unconfirmed",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))

            isolatedCoordinator().recover(passphrase)
            assertFalse("A successful retry clears the in-process durability block",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
        } finally {
            fixtureRuntimeHooks.failParentDirectorySyncOnce = false
            passphrase.fill('\u0000')
            if (journal.exists()) check(journal.delete())
        }
    }

    @Test
    fun recoverCleansOnlyRecognizedMarkerlessRollbackPreparationArtifacts() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val database = File(journal, "database.db").apply { writeText("partial encrypted database") }
        val archive = File(journal, "files.glb").apply { writeText("partial encrypted archive") }
        val markerTemp = File(journal, "restore.pending.tmp").apply { writeText("partial marker") }
        val passphrase = "partial-${UUID.randomUUID()}-${UUID.randomUUID()}".toCharArray()
        try {
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse("Recognized partial rollback files must be removed without a published marker", database.exists())
            assertFalse(archive.exists())
            assertFalse(markerTemp.exists())
            assertFalse("The empty markerless journal must be removed", journal.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            passphrase.fill(0.toChar())
            if (journal.exists()) check(journal.deleteRecursively())
        }
    }

    @Test
    fun markerlessUnknownJournalPreservesEvidenceAndCleansPlaintextExport() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val sentinel = File(journal, "owner-inspection-data.bin").apply {
            writeText("preserve this unknown journal entry", Charsets.UTF_8)
        }
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        val plaintextExport = File(context.filesDir, GlafiraPortableCoreSnapshot.PATH).apply {
            writeText("plaintext Core export", Charsets.UTF_8)
        }
        val passphrase = "markerless-${UUID.randomUUID()}-${UUID.randomUUID()}".toCharArray()
        try {
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertFalse("Recognized plaintext export must be removed before the unknown journal is reported",
                plaintextExport.exists())
            assertFalse("Empty snapshot directory must be removed", snapshotDirectory.exists())
            assertTrue("Unknown journal evidence must remain untouched", sentinel.isFile)
            assertEquals("preserve this unknown journal entry", sentinel.readText(Charsets.UTF_8))
        } finally {
            passphrase.fill(0.toChar())
            if (plaintextExport.exists()) check(plaintextExport.delete())
            if (snapshotDirectory.exists()) check(snapshotDirectory.delete())
            if (journal.exists()) check(journal.deleteRecursively())
        }
    }

    @Test
    fun markerPublishFailureLeavesNoActiveMarkerOrTemporaryFile() {
        val marker = rollbackOwnerMarker()
        assertFalse(marker.exists())
        assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(testRunId, beforePublish = { temporary ->
                assertTrue("The callback runs with a complete synced temporary record", temporary.isFile)
                assertEquals(testRunId, temporary.readText(Charsets.UTF_8))
                assertFalse("The final marker is not published before the callback", marker.exists())
                throw IOException("injected before atomic publish")
            })
        }
        assertFalse(marker.exists())
        assertTrue(marker.parentFile?.listFiles { file -> file.name.startsWith(".${marker.name}.") }?.isEmpty() != false)
    }

    @Test
    fun rollbackOwnerMarkerNoReplacePreservesInterveningMarker() {
        val marker = rollbackOwnerMarker()
        assertFalse(marker.exists())
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
            writeRollbackOwnerMarker(testRunId, beforePublish = { temporary ->
                assertTrue(temporary.isFile)
                assertEquals(testRunId, temporary.readText(Charsets.UTF_8))
                FileOutputStream(marker, false).use { output ->
                    output.write("competing-owner".toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            })
        }
        assertEquals("competing-owner", marker.readText(Charsets.UTF_8))
        assertTrue(marker.parentFile?.listFiles { file -> file.name.startsWith(".${marker.name}.") }?.isEmpty() != false)
        marker.delete()
    }

    @Test
    fun fixtureRootOwnerMarkerNoReplacePreservesInterveningMarker() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val root = File(appContext.cacheDir, ".glafira-backup-test-staging-$runId")
        assertTrue(root.mkdir())
        val marker = fixtureRootOwnerMarker(root)
        try {
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
                writeFixtureRootOwnerMarker(runId, root, alias, beforePublish = { temporary ->
                    assertTrue(temporary.isFile)
                    assertEquals("$runId\n$alias", temporary.readText(Charsets.UTF_8))
                    marker.writeText("competing-owner", Charsets.UTF_8)
                })
            }
            assertEquals("competing-owner", marker.readText(Charsets.UTF_8))
            assertTrue(root.listFiles().orEmpty().none { it.name.startsWith(".fixture.owner.") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun orphanedRollbackOwnerTemporaryMarkerReclaimsOnlyItsExactFixtureAndKey() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val root = File(appContext.cacheDir, "glafira-backup-test-$runId")
        assertTrue(root.mkdir())
        val cipher = GlafiraRollbackSnapshotCipher(alias)
        val aliasMarker = fixtureKeyOwnerMarker(alias, runId)
        val rollbackDirectory = File(root, "no-backup").apply { mkdir() }
        val temporary = File(rollbackDirectory, ".glafira-backup-instrumentation-owner.$runId.${UUID.randomUUID()}.tmp")
        try {
            writeFixtureRootOwnerMarker(runId, root, alias)
            registerFixtureKeyAlias(alias, runId)
            val source = File(root, "key-source").apply { writeText("owned-fixture-key") }
            cipher.encrypt(source, File(root, "key-cipher"))
            assertTrue("The test creates the exact fixture key", cipher.keyExists())
            FileOutputStream(temporary, false).use { output ->
                output.write(runId.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }

            cleanupOwnedLeftoverRollbackFixture()

            assertFalse("Interrupted fixture root is reclaimed", root.exists())
            assertFalse("Interrupted rollback-owner temporary marker is reclaimed", temporary.exists())
            assertFalse("Durable alias owner marker is reclaimed with its fixture", aliasMarker.exists())
            assertFalse("Keystore key is reclaimed from the exact owner record", cipher.keyExists())
        } finally {
            if (root.exists()) root.deleteRecursively()
            if (temporary.exists()) temporary.delete()
            if (aliasMarker.exists()) aliasMarker.delete()
            runCatching { cipher.deleteKey() }
        }
    }

    @Test
    fun missingAliasOwnerLookupKeepsDurableMarkerUntilOrphanSweep() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val root = File(appContext.cacheDir, "glafira-backup-test-$runId")
        assertTrue(root.mkdir())
        val cipher = GlafiraRollbackSnapshotCipher(alias)
        val aliasMarker = fixtureKeyOwnerMarker(alias, runId)
        try {
            writeFixtureRootOwnerMarker(runId, root, alias)
            registerFixtureKeyAlias(alias, runId)
            val source = File(root, "source").apply { writeText("owned-key-material") }
            cipher.encrypt(source, File(root, "encrypted"))
            assertTrue("The fixture creates the Keystore key before cleanup", cipher.keyExists())

            // Simulate a cleanup lookup miss without deleting the durable ownership record.
            clearFixtureKeyAliasOwner(alias, runId) { _, _ ->
                File(appContext.noBackupFilesDir, "missing-owner-$runId")
            }
            assertTrue("The actual durable alias marker remains intact", aliasMarker.isFile)

            cleanupOwnedLeftoverRollbackFixture()

            assertFalse("The orphan fixture root is reclaimed", root.exists())
            assertFalse("The durable alias marker is removed after safe key cleanup", aliasMarker.exists())
            assertFalse("The exact fixture Keystore key is reclaimed", cipher.keyExists())
        } finally {
            if (root.exists()) root.deleteRecursively()
            if (aliasMarker.exists()) aliasMarker.delete()
            runCatching { cipher.deleteKey() }
        }
    }

    @Test
    fun fixtureKeyAliasRegistrationDoesNotReplaceInterveningMarker() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val marker = fixtureKeyOwnerMarker(alias, runId)
        assertFalse(marker.exists())
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
            registerFixtureKeyAlias(alias, runId, beforePublish = { temporary ->
                assertTrue(temporary.isFile)
                assertEquals(alias, temporary.readText(Charsets.UTF_8))
                marker.writeText("competing-alias-owner", Charsets.UTF_8)
            })
        }
        assertEquals("competing-alias-owner", marker.readText(Charsets.UTF_8))
        assertTrue(marker.parentFile?.listFiles { file -> file.name.startsWith(".\${marker.name}.") }?.isEmpty() != false)
        marker.delete()
    }

    @Test
    fun interruptedFixtureRootOwnerTemporaryRecordIsReclaimed() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val root = File(appContext.cacheDir, ".glafira-backup-test-staging-$runId")
        assertTrue(root.mkdir())
        val temporary = File(root, ".fixture.owner.$runId.\${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write("$runId\n$alias".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            cleanupOwnedLeftoverRollbackFixture()
            assertFalse("The exact interrupted staging root is reclaimed", root.exists())
            assertFalse("Its temporary owner record is reclaimed", temporary.exists())
        } finally {
            if (root.exists()) root.deleteRecursively()
        }
    }

    @Test
    fun rollbackJournalReservationNeverReplacesEmptyOrNonemptyConcurrentDirectory() {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val passphrase = "no-replace-journal-publication".toCharArray()
        var hookCreatedJournal = false
        try {
            fixtureRuntimeHooks.beforeRollbackJournalReservation = {
                hookCreatedJournal = journal.mkdir()
                check(hookCreatedJournal)
            }
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
                isolatedCoordinator().prepareRollback(passphrase)
            }
            assertTrue("The concurrently-created empty journal directory survives", journal.isDirectory)
            assertEquals("The empty competing directory remains empty", 0, journal.list()?.size ?: -1)
            assertTrue(
                "Failed publication removes only its own staging directory",
                context.noBackupFilesDir.listFiles { file ->
                    file.name.startsWith(".glafira-restore-journal-staging-")
                }.orEmpty().isEmpty()
            )

            deleteTreeWithoutFollowingLinks(journal.toPath())
            hookCreatedJournal = false
            val sentinel = File(journal, "concurrent-owner-sentinel")
            fixtureRuntimeHooks.beforeRollbackJournalReservation = {
                hookCreatedJournal = journal.mkdir()
                check(hookCreatedJournal)
                sentinel.writeText("must-survive")
            }
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
                isolatedCoordinator().prepareRollback(passphrase)
            }
            assertEquals("must-survive", sentinel.readText())
            assertTrue("The concurrently-created nonempty journal directory survives", journal.isDirectory)
        } finally {
            fixtureRuntimeHooks.beforeRollbackJournalReservation = null
            passphrase.fill(0.toChar())
            if (hookCreatedJournal && journal.exists()) deleteTreeWithoutFollowingLinks(journal.toPath())
        }
    }

    @Test
    fun coordinatorArchiveContainsCoreDatabaseSnapshot() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
    fun recoverRejectsDanglingPendingMarkerWithoutDeletingRollbackEvidence() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val marker = File(journal, "restore.pending")
        val rollbackDatabase = File(journal, "database.db").apply { writeText("rollback database evidence") }
        val rollbackArchive = File(journal, "files.glb").apply { writeText("rollback archive evidence") }
        val danglingTarget = File(context.cacheDir, "missing-restore-pending-target")
        val passphrase = "dangling-marker-evidence".toCharArray()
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
    fun recoverRemovesDanglingRollbackTempSymlinkWithoutFollowingTarget() = runBlocking {
        val stale = File(context.cacheDir, "glafira-rollback-recovery-dangling.tmp")
        val target = File(context.cacheDir, "missing-rollback-recovery-target")
        val passphrase = "dangling-temp-link-cleanup".toCharArray()
        try {
            Files.createSymbolicLink(stale.toPath(), target.toPath())
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            isolatedCoordinator().recover(passphrase)
            assertFalse(Files.exists(stale.toPath(), LinkOption.NOFOLLOW_LINKS))
            assertFalse(target.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            Files.deleteIfExists(stale.toPath())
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
        val passphrase = "dangling-committed-evidence".toCharArray()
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
        val passphrase = "recover-unit-contract".toCharArray()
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
        val passphrase = "failed-restore-preflight-plaintext".toCharArray()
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
    fun committedMarkerIsRestoredWhenJournalDirectoryRemovalFails() = runBlocking {
        store.enqueue(task("committed-journal-directory-delete"))
        val coordinator = isolatedCoordinator()
        val passphrase = "committed-journal-directory-delete-failure".toCharArray()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 2
            assertThrows(IOException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            assertTrue("The incomplete journal directory must remain", journal.isDirectory)
            assertTrue(
                "The committed marker must be restored after directory deletion fails",
                File(journal, "restore.committed").isFile
            )
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 0
            isolatedCoordinator().recover(passphrase)
            assertFalse("A later recovery pass removes the fully cleaned journal", journal.exists())
            assertTrue("The restored task remains committed", store.getTask("committed-journal-directory-delete") != null)
        } finally {
            fixtureRuntimeHooks.failCommittedJournalDirectoryDeleteCount = 0
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedRestoreSurfacesJournalCleanupFailureWithoutRepeatingSnapshotDeletion() = runBlocking {
        store.enqueue(task("live-state-before-committed-cleanup"))
        val coordinator = isolatedCoordinator()
        val passphrase = "committed-cleanup-pending-contract".toCharArray()
        val archive = coordinator.create(passphrase)
        fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls = 0
        fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls = 0
        fixtureRuntimeHooks.journalDirectorySyncCalls = 0
        fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 2
        try {
            val failure = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }
            val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
            assertTrue(
                "If cleanup leaves the journal directory behind, a committed marker must remain to retry recovery",
                !journal.exists() || File(journal, "restore.committed").isFile
            )
            assertTrue("Fast dispatch gate remains closed until committed cleanup is retried",
                GlafiraBackupRecoveryStatus.hasInterruptedRestoreFast(context))
            assertEquals(
                "The portable snapshot parent must be synced once; the catch path must not repeat deletion",
                1,
                fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls
            )
            assertEquals(1, fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls)
            assertTrue("The committed archive state remains available after the first cleanup failure",
                store.getTask("live-state-before-committed-cleanup") != null)
            fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 0
            isolatedCoordinator().recover(passphrase)
            assertFalse("A successful retry removes the retained journal",
                File(context.noBackupFilesDir, "glafira-restore-journal").exists())
        } finally {
            fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 0
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun failedRestoreRemovesPlaintextExportWhenRollbackAlsoFails() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-failed-restore-plaintext".toCharArray()
        val archive = coordinator.create(passphrase)
        // The selected archive intentionally lacks this task. A failed rollback must restore
        // the pre-restore database rather than leave the selected archive's state in place.
        store.enqueue(task("restore-failure-existing-task"))
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        try {
            withOwnedRollbackKey {
                fixtureRuntimeHooks.failPauseForRestoreCount = 2
                fixtureRuntimeHooks.armPlaintextSnapshotDirectorySyncOnLastPauseFailure = true
                val failure = assertThrows(IOException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertTrue("The rollback failure remains attached to the original restore failure",
                    failure.suppressed.any { it is IllegalStateException })
                assertTrue("Catch-path plaintext cleanup fsync failure remains attached to the original restore failure",
                    failure.suppressed.any { it is IOException && it.message?.contains("parent-directory fsync") == true })
                assertTrue("Catch-path cleanup removed the snapshot before attempting its parent fsync",
                    fixtureRuntimeHooks.plaintextSnapshotAbsentAtParentDirectorySyncFailure)
                assertFalse("Failed restore must not leave its plaintext snapshot directory", snapshotDirectory.exists())
                assertTrue("Rollback journal remains available for owner recovery", File(journal, "restore.pending").isFile)
                assertTrue("Original Core task remains present after failed restore",
                    store.getTask("restore-failure-existing-task") != null)
                fixtureRuntimeHooks.failPauseForRestoreCount = 0
                isolatedCoordinator().recover(passphrase)
                assertFalse("Owner recovery clears the retained rollback journal", journal.exists())
                assertTrue("Original Core task remains present after owner recovery",
                    store.getTask("restore-failure-existing-task") != null)
            }
        } finally {
            fixtureRuntimeHooks.failPauseForRestoreCount = 0
            fixtureRuntimeHooks.armPlaintextSnapshotDirectorySyncOnLastPauseFailure = false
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-trace-backup-passphrase".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
    fun restoreRejectsUnexpectedReservedSnapshotEntryBeforeRollbackOrMutation() = runBlocking {
        store.enqueue(task("reserved-snapshot-preflight"))
        val passphrase = "GLAFIRA-reserved-snapshot-preflight".toCharArray()
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        val snapshotFile = File(context.filesDir, GlafiraPortableCoreSnapshot.PATH)
        var archive: File? = null
        try {
            check(snapshotDirectory.mkdir())
            GlafiraPortableCoreSnapshot(store).exportTo(snapshotFile)
            File(snapshotDirectory, "unexpected-sibling.bin").writeText("unowned-snapshot-data")
            archive = BackupArchive.create(context, passphrase)
            check(snapshotDirectory.deleteRecursively())

            val failure = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { isolatedCoordinator().restore(checkNotNull(archive), passphrase) }
            }
            assertTrue("The archive is rejected specifically for reserved-directory extras",
                failure.message?.contains("зарезервированном каталоге") == true)
            assertFalse("Preflight rejection occurs before rollback journal publication",
                File(context.noBackupFilesDir, "glafira-restore-journal").exists())
            assertNotNull("Current Core task state remains untouched",
                store.getTask("reserved-snapshot-preflight"))
        } finally {
            if (snapshotDirectory.exists()) check(snapshotDirectory.deleteRecursively())
            archive?.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun authenticatedArchiveWithMalformedPortableCoreIsRejectedBeforeRollbackOrMutation() = runBlocking {
        store.enqueue(task("must-survive-invalid-snapshot"))
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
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
            val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
            check(journal.mkdirs())
            val sentinel = File(journal, "must-survive-pre-rollback-validation")
            sentinel.writeText("pre-rollback-sentinel", Charsets.UTF_8)
            withOwnedRestoreJournal {
                try {
                    val failure = assertThrows(IllegalArgumentException::class.java) {
                        runBlocking { isolatedCoordinator().restore(archive, passphrase) }
                    }
                    assertEquals("Неполный набор таблиц Core.", failure.message)
                    assertEquals("must-survive-invalid-snapshot", store.getTask("must-survive-invalid-snapshot")?.taskId)
                    assertFalse(File(journal, "restore.pending").exists())
                    assertTrue("Validation must reject before prepareRollback can clear the journal directory.", sentinel.isFile)
                    assertEquals("pre-rollback-sentinel", sentinel.readText(Charsets.UTF_8))
                } finally {
                    // This sentinel journal is deliberately test-created and has no rollback
                    // ownership record. Remove only our sentinel and then its empty directory
                    // before withOwnedRestoreJournal performs installation-key cleanup.
                    if (sentinel.exists()) check(sentinel.delete())
                    if (journal.exists() && journal.list().orEmpty().isEmpty()) {
                        check(journal.delete()) { "Could not remove the empty test sentinel journal." }
                    }
                }
            }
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
        val passphrase = "GLAFIRA-provider-model-backup-test".toCharArray()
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
        val passphrase = "GLAFIRA-invalid-model-backup-test".toCharArray()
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
        val passphrase = "GLAFIRA-clean-install-restore-test-2026".toCharArray()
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
        val passphrase = "GLAFIRA-rollback-canary-test-2026".toCharArray()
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
        val passphrase = "GLAFIRA-rollback-key-lifecycle".toCharArray()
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
    fun committedRestoreReportsSuccessWhenJournalCleanupMustBeRetried() = runBlocking {
        store.enqueue(task("restore-cleanup-pending"))
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-committed-cleanup-pending".toCharArray()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            withOwnedRollbackKey {
                // Fail both the initial cleanup and its immediate recovery retry. The
                // durable commit is already published, so restore reports a committed-but-
                // cleanup-pending error while preserving the journal for a later cleanup pass.
                fixtureRuntimeHooks.failCommittedCleanupCount = 2
                val failure = runCatching { coordinator.restore(archive, passphrase) }.exceptionOrNull()
                assertTrue("Restore surfaces committed-but-cleanup-pending state: $failure",
                    failure is CommittedRestoreCleanupPendingException)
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
    fun committedRestoreSameAttemptRetryDoesNotRepeatDurableSnapshotCleanupSync() = runBlocking {
        store.enqueue(task("restore-snapshot-cleanup-retry"))
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-snapshot-cleanup-same-attempt".toCharArray()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            withOwnedRollbackKey {
                fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls = 0
                fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls = 0
                fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 1

                coordinator.restore(archive, passphrase)

                assertFalse("The same-attempt recovery retry completes committed journal cleanup", journal.exists())
                assertEquals("Snapshot parent fsync occurs once across cleanup and immediate retry",
                    1, fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCalls)
                assertEquals("That one snapshot parent fsync is confirmed durable",
                    1, fixtureRuntimeHooks.plaintextSnapshotDirectorySyncCompletedCalls)
                assertTrue("Restored Core task remains committed",
                    store.getTask("restore-snapshot-cleanup-retry") != null)
            }
        } finally {
            fixtureRuntimeHooks.failJournalDirectorySyncAfterSnapshotCleanupCount = 0
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun v3RecoveryReentersAfterFreshCoordinatorConstruction() = run {
        runBlocking {
            val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
            val marker = File(journal, "restore.pending")
            val journalOwner = File(journal, "test-owner")
            val rollbackDatabase = File(journal, "database.db")
            val rollbackArchive = File(journal, "files.glb")
            val owner = File(context.noBackupFilesDir, "glafira-v3-reentry-test-owner")
            val knownGood = File(context.filesDir, "v3-reentry-known-good.txt")
            val createdAfterMarker = File(context.filesDir, "v3-reentry-created-after-marker.txt")
            val runId = testRunId
                val passphrase = "GLAFIRA-${UUID.randomUUID()}-${UUID.randomUUID()}".toCharArray()
            var expectedTask: GlafiraTask? = null
            var ownsFixture = false
            var primaryFailure: Throwable? = null

            try {
                withFixtureLocks {
                    run {
                        if (owner.exists()) {
                            val previous = owner.readText(Charsets.UTF_8)
                            if (journal.exists()) {
                                check(rollbackOwnerMarker().isFile && rollbackOwnerMarker().readText(Charsets.UTF_8) == previous)
                                check(journal.deleteRecursively())
                                if (rollbackKeyExists()) deleteFixtureRollbackKey()
                            } else check(!rollbackKeyExists()) {
                                "Refusing to delete a rollback key without its owned journal."
                            }
                            check(!knownGood.exists() || knownGood.delete())
                            check(!createdAfterMarker.exists() || createdAfterMarker.delete())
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
                            // Simulate a legacy V3 journal that records a non-default Keystore alias.
                            File(journal, "rollback-key-alias").writeText(rollbackCipher.keyAlias, Charsets.UTF_8)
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
                assertFalse("Legacy rollback alias metadata must be removed after committed cleanup",
                    File(journal, "rollback-key-alias").exists())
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
                                    check(rollbackOwnerMarker().isFile && rollbackOwnerMarker().readText(Charsets.UTF_8) == runId)
                                    if (rollbackKeyExists()) deleteFixtureRollbackKey()
                                    check(journal.deleteRecursively())
                                } else check(!rollbackKeyExists()) {
                                    "Refusing to delete an installation rollback key without its owned journal."
                                }
                                clearRollbackOwnerMarker(runId)
                                check(!knownGood.exists() || knownGood.delete())
                                check(!createdAfterMarker.exists() || createdAfterMarker.delete())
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
    fun recoveryRejectsCommittedJournalSymlinkWithoutTouchingTargetArtifacts() = runBlocking {
        val runId = testRunId
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val target = File(context.cacheDir, "committed-journal-target-$runId").apply { check(mkdir()) }
        val committed = File(target, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(target, "database.db").apply { writeText("must-survive") }
        val archive = File(target, "files.glb").apply { writeText("must-survive-too") }
        val passphrase = "GLAFIRA-committed-journal-link".toCharArray()
        try {
            Files.createSymbolicLink(journal.toPath(), target.toPath())
            val failure = assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue("Recovery must stop at the explicit journal symlink guard",
                failure.message.orEmpty().contains("символическ"))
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
        val passphrase = "committed-snapshot-parent-fsync".toCharArray()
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
        val plaintextSnapshot = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        val plaintextExport = File(plaintextSnapshot, "core-portable-v2.json").apply {
            writeText("fixture-only plaintext task/result data")
        }
        val passphrase = "committed-cleanup-reentry".toCharArray()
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

    companion object {
        private const val MAINTENANCE_TIMEOUT_MILLIS = 10_000L
        private val FIXTURE_LIFETIME_PROCESS_LOCK = java.util.concurrent.locks.ReentrantLock(true)
    }

    @Test
    fun backupArchiveExcludesAndPreservesLocalPasswordVault() = runBlocking {
        val passphrase = "GLAFIRA-local-vault-backup-2026".toCharArray()
        val vault = File(context.filesDir, "password_vault.enc")
        val vaultBytes = "device-local-secret-vault".toByteArray(Charsets.UTF_8)
        val before = File(context.filesDir, "before-backup.txt").apply { writeText("preserve") }
        val after = File(context.filesDir, "after-backup.txt")
        val archive = BackupArchive.create(context, passphrase)
        try {
            vault.writeBytes(vaultBytes)
            // Re-create the archive with the vault present: it must still be excluded.
            archive.delete()
            val protectedArchive = BackupArchive.create(context, passphrase)
            try {
                val missingVault = runCatching {
                    BackupArchive.verifyContains(context, protectedArchive, passphrase, "password_vault.enc")
                }.exceptionOrNull()
                assertTrue("The local-only vault must not be exported", missingVault is IllegalArgumentException)
                after.writeText("created after selected backup")
                BackupArchive.restore(context, protectedArchive, passphrase)
                assertArrayEquals("Restore must preserve the device-local vault byte-for-byte", vaultBytes, vault.readBytes())
                assertTrue(before.isFile)
                assertFalse("Ordinary files absent from the selected backup are removed", after.exists())
            } finally {
                protectedArchive.delete()
            }
        } finally {
            archive.delete()
            vault.delete()
            before.delete()
            after.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun restoreReplacementRegistryDeletesOnlyRegisteredFilesAndFailsClosed() {
        val owned = File(context.filesDir, "owned.restore-tmp").apply { writeText("owned-cleartext") }
        val unowned = File(context.filesDir, "unowned.restore-tmp").apply { writeText("must-remain") }
        val registry = File(context.noBackupFilesDir, ".glafira-restore-temp-registry.json")
        try {
            BackupArchive.registerRestoreReplacementTemp(context, "owned.restore-tmp")
            assertTrue(BackupArchive.hasRestoreReplacementTemps(context))
            BackupArchive.cleanupRestoreReplacementTemps(context)
            assertFalse("Only the registered replacement is deleted", owned.exists())
            assertTrue("Unknown similarly named files are preserved", unowned.isFile)
            assertFalse(BackupArchive.hasRestoreReplacementTemps(context))
            registry.writeText("{corrupt")
            assertTrue("A corrupt ownership registry is recovery evidence, never a clean state",
                BackupArchive.hasRestoreReplacementTemps(context))
        } finally {
            owned.delete()
            unowned.delete()
            registry.delete()
        }
    }

    @Test
    fun legacyRollbackVerificationTempsKeepDispatchBlocked() {
        val legacyCommitted = File(context.cacheDir, "glafira-committed-rollback-verify-$testRunId.tmp")
        val legacyUncommitted = File(context.cacheDir, "glafira-uncommitted-rollback-verify-$testRunId.tmp")
        try {
            legacyCommitted.writeText("temporary plaintext")
            assertTrue("Legacy committed verification temp blocks dispatch",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
            legacyCommitted.delete()
            legacyUncommitted.writeText("temporary plaintext")
            assertTrue("Legacy uncommitted verification temp blocks dispatch",
                GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
        } finally {
            legacyCommitted.delete()
            legacyUncommitted.delete()
        }
        assertFalse("Removing all legacy verification temps releases the gate",
            GlafiraBackupRecoveryStatus.hasInterruptedRestore(context))
    }

    @Test
    fun executePendingMessageRechecksNetworkBeforeEachClaim() = runBlocking {
        val pending = PendingMessage(
            projectId = "network-recheck",
            agentName = "ГЛАФИРА",
            text = "must not be claimed after connectivity disappears",
            time = "12:00"
        )
        var networkChecks = 0
        var claims = 0
        val provider: (Context) -> Boolean = {
            networkChecks++
            networkChecks == 1
        }
        val claim: suspend (PendingMessageStore, String) -> PendingMessage? = { _, _ ->
            claims++
            null
        }
        repeat(2) {
            executePendingMessage(
                context,
                pending,
                "network test",
                networkAvailableProvider = provider,
                claimPending = claim
            )
        }
        assertEquals("Each queued message attempt must re-check validated connectivity", 2, networkChecks)
        assertEquals("The second message is not claimed after connectivity drops", 1, claims)
    }

    @Test
    fun committedCleanupFailureSurfacesTypedPendingException() = runBlocking {
        val passphrase = "GLAFIRA-committed-cleanup-pending-2026".toCharArray()
        val archive = isolatedCoordinator().create(passphrase)
        try {
            fixtureRuntimeHooks.failCommittedCleanupCount = 2
            val failure = runCatching { isolatedCoordinator().restore(archive, passphrase) }.exceptionOrNull()
            assertTrue("Committed cleanup must use its typed recovery exception: $failure",
                failure is CommittedRestoreCleanupPendingException)
            assertNotNull((failure as CommittedRestoreCleanupPendingException).verification)
            assertTrue("The durable committed journal remains a recovery gate",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            fixtureRuntimeHooks.failCommittedCleanupCount = 0
            isolatedCoordinator().recover(passphrase)
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            fixtureRuntimeHooks.failCommittedCleanupCount = 0
            archive.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun v2RecoveryDoesNotDeleteAnUnrelatedRollbackKeystoreKey() = runBlocking {
        val passphrase = "GLAFIRA-v2-key-preservation-2026".toCharArray()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val owner = File(context.noBackupFilesDir, "glafira-v2-recovery-owner")
        val runId = testRunId
        val seed = File(context.cacheDir, "v2-key-seed-$runId").apply { writeText("seed") }
        val encryptedSeed = File(context.cacheDir, "v2-key-seed-$runId.enc")
        var source: File? = null
        var archive: File? = null
        var ownsFixture = false
        try {
            withFixtureLocks {
                assertFalse(journal.exists())
                assertFalse(rollbackCipher.keyExists())
                writeRollbackOwnerMarker(runId)
                owner.writeText(runId, Charsets.UTF_8)
                ownsFixture = true
                rollbackCipher.encrypt(seed, encryptedSeed)
                check(rollbackCipher.keyExists())
                source = store.prepareConsistentSnapshotSource()
                archive = BackupArchive.create(context, passphrase)
                check(journal.mkdir())
                check(checkNotNull(source).copyTo(File(journal, "database.db"), overwrite = false).isFile)
                check(checkNotNull(archive).copyTo(File(journal, "files.glb"), overwrite = false).isFile)
                File(journal, "restore.pending").writeText("GLAFIRA_RESTORE_ROLLBACK_V2", Charsets.UTF_8)
            }
            isolatedCoordinator().recover(passphrase)
            assertFalse("V2 recovery must finish and remove its journal", journal.exists())
            assertTrue("V2 never owned the installation rollback alias", rollbackCipher.keyExists())
        } finally {
            withFixtureLocks {
                if (ownsFixture && owner.isFile && owner.readText(Charsets.UTF_8) == runId) {
                    if (journal.exists()) {
                        val allowed = setOf("database.db", "files.glb", "restore.pending", "restore.committed")
                        val entries = journal.list()!!.toSet()
                        check(entries.all { it in allowed }) { "Preserving unexpected V2 journal entries: $entries" }
                        entries.forEach { name -> check(File(journal, name).delete()) }
                        check(journal.delete())
                    }
                    if (rollbackCipher.keyExists()) deleteFixtureRollbackKey()
                    clearRollbackOwnerMarker(runId)
                    check(owner.delete())
                }
            }
            source?.delete()
            archive?.delete()
            seed.delete()
            encryptedSeed.delete()
            passphrase.fill('\u0000')
        }
    }


    @Test
    fun restorePreflightRejectsJournalRootSymlinkBeforeOpeningSelectedArchive() = runBlocking {
        val passphrase = "GLAFIRA-journal-root-symlink-2026".toCharArray()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val target = File(context.cacheDir, "journal-root-symlink-target-$testRunId").apply { check(mkdir()) }
        val missingArchive = File(context.cacheDir, "archive-must-not-be-opened-$testRunId.glb")
        try {
            android.system.Os.symlink(target.absolutePath, journal.absolutePath)
            val failure = runCatching {
                isolatedCoordinator().restore(missingArchive, passphrase)
            }.exceptionOrNull()
            assertTrue("The journal root is rejected before the missing archive is inspected: $failure",
                failure is IOException && failure.message?.contains("символической ссылкой") == true)
            assertTrue("The symlink target remains untouched", target.isDirectory)
        } finally {
            if (Files.isSymbolicLink(journal.toPath())) Files.delete(journal.toPath())
            target.deleteRecursively()
            passphrase.fill('\u0000')
        }
    }

    @Test
    fun recoveryRejectsUnexpectedReservedSnapshotEntryBeforeApplyingRollbackArchive() = runBlocking {
        val passphrase = "GLAFIRA-recovery-reserved-snapshot-2026".toCharArray()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val snapshotDirectory = File(context.filesDir, ".glafira-core-snapshot")
        val unexpected = File(snapshotDirectory, "unowned-recovery-sibling.bin")
        val liveFile = File(context.filesDir, "recovery-live-state.txt")
        val owner = File(context.noBackupFilesDir, "glafira-recovery-reserved-snapshot-owner")
        val runId = testRunId
        var ownsFixture = false
        try {
            withFixtureLocks {
                assertFalse(journal.exists())
                assertFalse(rollbackCipher.keyExists())
                assertFalse(snapshotDirectory.exists())
                liveFile.writeText("before-rollback-marker", Charsets.UTF_8)
                writeRollbackOwnerMarker(runId)
                owner.writeText(runId, Charsets.UTF_8)
                ownsFixture = true
                isolatedCoordinator().prepareRollback(passphrase)
                liveFile.writeText("mutated-after-rollback-marker", Charsets.UTF_8)
                check(snapshotDirectory.mkdir())
                unexpected.writeText("unowned-data", Charsets.UTF_8)
            }
            val failure = runCatching { isolatedCoordinator().recover(passphrase) }.exceptionOrNull()
            assertTrue("Recovery wraps validation failures while preserving the original cause: $failure",
                failure is IllegalStateException)
            assertCauseContains(requireNotNull(failure), "посторонние данные")
            assertTrue("The recovery journal remains available for a safe retry", journal.isDirectory)
            assertEquals("mutated-after-rollback-marker", liveFile.readText(Charsets.UTF_8))
            assertEquals("unowned-data", unexpected.readText(Charsets.UTF_8))
        } finally {
            withFixtureLocks {
                if (ownsFixture && owner.isFile && owner.readText(Charsets.UTF_8) == runId) {
                    if (journal.exists()) {
                        val allowed = setOf("database.db", "files.glb", "restore.pending", "restore.committed")
                        val entries = journal.list()?.toSet() ?: emptySet()
                        check(entries.all { it in allowed }) { "Preserving unexpected rollback journal entries: $entries" }
                        entries.forEach { name ->
                            val artifact = File(journal, name)
                            check(artifact.isFile && !Files.isSymbolicLink(artifact.toPath()))
                            check(artifact.delete())
                        }
                        check(journal.delete())
                    }
                    if (rollbackCipher.keyExists()) deleteFixtureRollbackKey()
                    clearRollbackOwnerMarker(runId)
                    check(owner.delete())
                }
                if (snapshotDirectory.exists()) check(snapshotDirectory.deleteRecursively())
                liveFile.delete()
            }
            passphrase.fill('\u0000')
        }
    }


    @Test
    fun ownerCanQuarantineNonemptyUnmarkedJournalWithoutLosingEvidence() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val rollbackDatabase = File(journal, "database.db")
        val rollbackArchive = File(journal, "files.glb")
        val rollbackTemp = File(context.cacheDir, "glafira-rollback-recovery-owner-review-${UUID.randomUUID()}.tmp")
            .apply { writeText("stale-temp") }
        var preserved: File? = null
        var createdJournal = false
        try {
            check(journal.mkdir()) { "Could not exclusively create markerless journal fixture." }
            createdJournal = true
            rollbackDatabase.writeText("partial-database-stage")
            rollbackArchive.writeText("partial-archive-stage")
            assertTrue("A nonempty markerless journal exposes the owner-review action",
                GlafiraCoreBackupCoordinator.hasUnmarkedRollbackJournal(context))
            val preservedJournal = isolatedCoordinator().preserveUnmarkedRollbackJournalForOwnerReview()
            preserved = preservedJournal
            assertFalse("The active journal path is released only after quarantine", journal.exists())
            assertEquals("partial-database-stage", File(preservedJournal, "database.db").readText())
            assertEquals("partial-archive-stage", File(preservedJournal, "files.glb").readText())
            isolatedCoordinator().recover(CharArray(0))
            assertFalse("Verified stale plaintext recovery temp is removed", rollbackTemp.exists())
            assertFalse("The active recovery gate is clear after quarantine and cleanup",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            preserved?.let { if (it.exists()) deleteTreeWithoutFollowingLinks(it.toPath()) }
            if (createdJournal && journal.exists()) deleteTreeWithoutFollowingLinks(journal.toPath())
            Files.deleteIfExists(rollbackTemp.toPath())
        }
    }

}
