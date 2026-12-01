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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    private class FixtureBackupRuntimeHooks : GlafiraBackupRuntimeHooks {
        var failCommittedCleanupOnce = false
        var failCommittedCleanupCount = 0
        var failCommitMarkerDirectorySyncOnce = false
        var commitMarkerDirectorySyncAttempts = 0
        var pauseCount = 0
        override suspend fun <T> withPaused(block: () -> T): T {
            pauseCount++
            return block()
        }
        val pauseContexts = mutableListOf<Context>()
        val resolvedPreferenceFiles = mutableListOf<File>()
        val syncedPreferenceFiles = mutableListOf<File>()
        override fun pauseForRestore(context: Context) { pauseContexts += context }
        override fun safePreferencesFile(context: Context): File =
            File(File(context.applicationInfo.dataDir, "shared_prefs"), "glafira_prefs.xml").also {
                resolvedPreferenceFiles += it
            }
        override fun afterPreferencesFileSync(file: File) {
            syncedPreferenceFiles += file.canonicalFile
        }
        override fun beforeCommittedJournalCleanup() {
            if (failCommittedCleanupOnce || failCommittedCleanupCount > 0) {
                failCommittedCleanupOnce = false
                if (failCommittedCleanupCount > 0) failCommittedCleanupCount--
                throw IOException("injected interruption before committed journal cleanup")
            }
        }
        override fun beforeCommittedMarkerDirectorySync() {
            commitMarkerDirectorySyncAttempts++
            if (failCommitMarkerDirectorySyncOnce) {
                failCommitMarkerDirectorySyncOnce = false
                throw IOException("injected failure on first committed-marker directory fsync")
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
            fixtureRuntimeHooks.resolvedPreferenceFiles.clear()
            fixtureRuntimeHooks.syncedPreferenceFiles.clear()
            val aliasSuffix = testRunId.replace("-", "")
            rollbackCipher = GlafiraRollbackSnapshotCipher("glafira_test_rollback_$aliasSuffix")
            check(rollbackCipher.keyAlias != GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS)
            fixtureStagingRoot = File(appContext.cacheDir, ".glafira-backup-test-staging-$testRunId")
            check(fixtureStagingRoot.mkdir()) { "Could not exclusively create backup fixture staging root." }
            createdFixtureStagingRoot = true
            testRoot = File(appContext.cacheDir, "glafira-backup-test-$testRunId")
            prepareAndPublishFixtureRoot(testRunId, rollbackCipher.keyAlias, fixtureStagingRoot, testRoot)
            createdFixtureStagingRoot = false
            createdFixtureRoot = true
            registerFixtureKeyAlias(rollbackCipher.keyAlias, testRunId)
            syncMarkerDirectory(appContext.cacheDir)
            ownsFixture = true
            context = IsolatedBackupTestContext(appContext, testRoot)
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
                    check(hasNoSymbolicLinkComponents(fixtureJournal.toPath(), testRoot.toPath()) &&
                        hasNoSymbolicLinkComponents(installationMarker.toPath(), testRoot.toPath()) &&
                        !Files.exists(installationMarker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        !Files.exists(fixtureJournal.toPath(), LinkOption.NOFOLLOW_LINKS)
                    ) {
                        "Preserving fixture root because rollback ownership/recovery evidence or a symlink remains."
                    }
                    checkFixtureRootOwnership(testRunId, testRoot)
                    deleteFixtureKeyIfOwned(rollbackCipher.keyAlias, testRunId)
                    val secondaryAlias = rollbackCipher.keyAlias + "_second"
                    val tertiaryAlias = rollbackCipher.keyAlias + "_third"
                    deleteFixtureKeyIfOwned(secondaryAlias, testRunId)
                    deleteFixtureKeyIfOwned(tertiaryAlias, testRunId)
                    deleteTreeWithoutFollowingLinks(testRoot.toPath())
                    syncMarkerDirectory(checkNotNull(testRoot.parentFile))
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

    private class IsolatedBackupTestContext(base: Context, private val root: File) : ContextWrapper(base) {
        private val databases = File(root, "databases").apply { mkdirs() }
        private val files = File(root, "files").apply { mkdirs() }; private val noBackup = File(root, "no-backup").apply { mkdirs() }; private val cache = File(root, "cache").apply { mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getApplicationInfo(): android.content.pm.ApplicationInfo =
            android.content.pm.ApplicationInfo(super.getApplicationInfo()).apply {
                dataDir = root.absolutePath
            }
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

    private fun writeRollbackOwnerMarker(
        runId: String,
        beforePublish: () -> Unit = {},
        writeTemporary: ((FileOutputStream, ByteArray) -> Unit)? = null,
        afterTemporaryWrite: () -> Unit = {},
        afterPublish: () -> Unit = {},
        syncDirectory: (File) -> Unit = { directory -> syncMarkerDirectory(directory) }
    ) {
        val marker = rollbackOwnerMarker()
        val parent = checkNotNull(marker.parentFile)
        check(!marker.exists()) { "A previous test-owned rollback operation must be recovered first." }
        val temporary = File(parent, ".${marker.name}.${UUID.randomUUID()}.tmp")
        try {
            beforePublish()
            val markerBytes = runId.toByteArray(Charsets.UTF_8)
            FileOutputStream(temporary, false).use { output ->
                if (writeTemporary != null) {
                    writeTemporary(output, markerBytes)
                } else {
                    output.write(markerBytes)
                    output.fd.sync()
                }
            }
            afterTemporaryWrite()
            check(temporary.renameTo(marker)) { "Could not atomically publish rollback owner marker." }
            // Once renamed, keep the complete marker if the parent fsync fails. It is
            // recovery evidence, not a partial marker that may safely be discarded.
            afterPublish()
            syncDirectory(parent)
        } catch (error: Throwable) {
            try {
                check(!temporary.exists() || temporary.delete()) { "Could not remove temporary owner marker." }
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

    private fun prepareAndPublishFixtureRoot(runId: String, alias: String, stagingRoot: File, finalRoot: File) {
        // Shared by real setUp and collision tests so ownership publication and rename
        // cannot silently diverge between the production fixture path and its regression.
        writeFixtureRootOwnerMarker(runId, stagingRoot, alias)
        publishFixtureRoot(stagingRoot, finalRoot)
    }

    private fun publishFixtureRoot(stagingRoot: File, finalRoot: File) {
        check(!finalRoot.exists() && !Files.isSymbolicLink(finalRoot.toPath())) {
            "Refusing to replace an existing backup fixture root."
        }
        check(stagingRoot.renameTo(finalRoot)) {
            "Could not atomically publish the owned backup fixture directory."
        }
    }

    private fun cleanupUnclaimedFixtureRoot(root: File?, createdByThisSetup: Boolean, runId: String?) {
        // The caller must prove it won the exclusive mkdir or staging-directory creation.
        // A fixture-looking path or absent marker is never ownership evidence.
        if (!createdByThisSetup || root == null || runId == null) return
        check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        deleteTreeWithoutFollowingLinks(root.toPath())
        // This path runs before fixture-key registration. The alias is deterministic from
        // runId, so a collision can refer to another live fixture's key; never delete it here.
        syncMarkerDirectory(appContext.cacheDir)
    }

    private fun fixtureRootOwnerMarker(root: File): File = File(root, "fixture.owner")

    private fun writeFixtureRootOwnerMarker(runId: String, root: File, alias: String) {
        val marker = fixtureRootOwnerMarker(root)
        check(!marker.exists()) { "Fixture root ownership marker already exists." }
        val temporary = File(root, ".fixture.owner.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write("$runId\n$alias".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            check(temporary.renameTo(marker)) { "Could not atomically publish fixture root ownership." }
            // A complete marker survives a directory-fsync failure so the next setup can
            // still prove ownership and safely reclaim this interrupted fixture.
            syncMarkerDirectory(root)
        } catch (error: Throwable) {
            if (temporary.exists()) temporary.delete()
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

    private fun hasNoSymbolicLinkComponents(path: Path, boundary: Path): Boolean {
        val normalizedBoundary = boundary.toAbsolutePath().normalize()
        var current: Path? = path.toAbsolutePath().normalize()
        if (current == null || !current.startsWith(normalizedBoundary)) return false
        while (current != null && current.startsWith(normalizedBoundary)) {
            if (Files.isSymbolicLink(current)) return false
            if (current == normalizedBoundary) return true
            current = current.parent
        }
        return false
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
            check(temporary.renameTo(marker)) { "Could not atomically publish fixture key ownership." }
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

    private fun deleteFixtureKeyIfOwned(alias: String, runId: String) {
        val marker = fixtureKeyOwnerMarker(alias, runId)
        if (!Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        check(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(marker.toPath()) &&
            marker.readText(Charsets.UTF_8) == alias
        ) { "Refusing to delete a fixture key without its exact per-alias ownership marker." }
        GlafiraRollbackSnapshotCipher(alias).deleteKey()
        clearFixtureKeyAliasOwner(alias, runId)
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
                // The fixture-root owner record always names the primary alias.
                // Secondary and tertiary aliases have their own external marker records.
                if (!rootOwner.isFile || Files.isSymbolicLink(rootOwner.toPath()) ||
                    rootOwner.readText(Charsets.UTF_8) != "$runId\n$expected"
                ) return@forEach
            }
            val journal = File(root, "no-backup/glafira-restore-journal")
            // A dangling link or a symlink in any parent component is recovery evidence,
            // not proof that the journal is absent. Preserve the key and fixture.
            val recoveryOwner = File(root, "no-backup/glafira-backup-instrumentation-owner")
            if (!hasNoSymbolicLinkComponents(journal.toPath(), root.toPath()) ||
                !hasNoSymbolicLinkComponents(recoveryOwner.toPath(), root.toPath()) ||
                Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.exists(recoveryOwner.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return@forEach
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
            val journal = File(root, "no-backup/glafira-restore-journal")
            val recoveryOwner = File(root, "no-backup/glafira-backup-instrumentation-owner")
            if (!hasNoSymbolicLinkComponents(journal.toPath(), root.toPath()) ||
                !hasNoSymbolicLinkComponents(recoveryOwner.toPath(), root.toPath()) ||
                Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.exists(recoveryOwner.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return@forEach
            // This directory-only pass has no independent Keystore alias claim. The
            // per-alias owner-marker pass above is the sole authority to delete keys.
            deleteTreeWithoutFollowingLinks(root.toPath())
            syncMarkerDirectory(appContext.cacheDir)
        }
    }

    @Test
    fun ownedJournalCleanupRejectsSymlinkedJournalBeforeDeletingRollbackKey() = runBlocking {
        val runId = testRunId
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val outside = File(context.cacheDir, "journal-link-target-$runId").apply { check(mkdir()) }
        val canary = File(outside, "canary.txt").apply { writeText("must-survive") }
        val source = File(context.cacheDir, "journal-link-source-$runId").apply { writeText("rollback-key") }
        val encrypted = File(context.cacheDir, "journal-link-encrypted-$runId")
        rollbackCipher.encrypt(source, encrypted)
        try {
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    withOwnedRollbackKey {
                        Files.createSymbolicLink(journal.toPath(), outside.toPath())
                    }
                }
            }
            assertTrue("Symlinked journal must not authorize deletion of the rollback key", rollbackCipher.keyExists())
            assertEquals("Cleanup must not follow the journal symlink", "must-survive", canary.readText())
        } finally {
            if (Files.isSymbolicLink(journal.toPath())) Files.delete(journal.toPath())
            rollbackCipher.deleteKey()
            val marker = rollbackOwnerMarker()
            if (marker.exists()) clearRollbackOwnerMarker(runId)
            source.delete()
            encrypted.delete()
            if (outside.exists()) deleteTreeWithoutFollowingLinks(outside.toPath())
        }
    }

    @Test
    fun fixtureRootOwnerMarkerPublicationNeverOverwritesExistingEvidence() {
        val runId = UUID.randomUUID().toString()
        val root = File(appContext.cacheDir, "owner-marker-atomic-$runId")
        assertTrue(root.mkdir())
        val marker = fixtureRootOwnerMarker(root).apply { writeText("pre-existing-owner") }
        try {
            assertThrows(IllegalStateException::class.java) {
                writeFixtureRootOwnerMarker(runId, root, "glafira_test_rollback_" + runId.replace("-", ""))
            }
            assertEquals("Existing ownership evidence must remain byte-for-byte intact", "pre-existing-owner", marker.readText())
            assertEquals("Failed publication must not leave temporary marker files", 1, root.listFiles().orEmpty().size)
        } finally {
            deleteTreeWithoutFollowingLinks(root.toPath())
        }
    }

    @Test
    fun failedSetupCollisionPreservesExistingRollbackKeyAndOwnerEvidence() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val existing = File(appContext.cacheDir, "glafira-backup-test-$runId")
        val staging = File(appContext.cacheDir, ".glafira-backup-test-staging-$runId")
        val source = File(appContext.cacheDir, "collision-source-$runId").apply { writeText("rollback fixture") }
        val encrypted = File(appContext.cacheDir, "collision-encrypted-$runId")
        val cipher = GlafiraRollbackSnapshotCipher(alias)
        try {
            assertTrue(existing.mkdir())
            writeFixtureRootOwnerMarker(runId, existing, alias)
            registerFixtureKeyAlias(alias, runId)
            cipher.encrypt(source, encrypted)
            assertTrue("Pre-existing fixture owns the deterministic alias", cipher.keyExists())
            assertTrue(staging.mkdir())
            assertThrows(IllegalStateException::class.java) {
                prepareAndPublishFixtureRoot(runId, alias, staging, existing)
            }
            cleanupUnclaimedFixtureRoot(staging, createdByThisSetup = true, runId = runId)

            assertTrue("Failed setup must preserve the pre-existing rollback key", cipher.keyExists())
            assertTrue("Failed setup must preserve the existing alias owner marker", fixtureKeyOwnerMarker(alias, runId).isFile)
            assertTrue("Failed setup must preserve the pre-existing fixture root", existing.isDirectory)
            assertTrue("Failed setup must preserve the existing fixture ownership record", fixtureRootOwnerMarker(existing).isFile)
        } finally {
            cipher.deleteKey()
            clearFixtureKeyAliasOwner(alias, runId)
            if (staging.exists()) deleteTreeWithoutFollowingLinks(staging.toPath())
            if (existing.exists()) deleteTreeWithoutFollowingLinks(existing.toPath())
            source.delete()
            encrypted.delete()
        }
    }

    @Test
    fun failedSetupPublicationCollisionPreservesPreexistingFixtureAndCanary() {
        val runId = UUID.randomUUID().toString()
        val existing = File(appContext.cacheDir, "glafira-backup-test-$runId")
        val staging = File(appContext.cacheDir, ".glafira-backup-test-staging-$runId")
        val emptyExisting = File(appContext.cacheDir, "glafira-backup-empty-test-$runId")
        val emptyStaging = File(appContext.cacheDir, ".glafira-backup-empty-staging-$runId")
        assertTrue(existing.mkdir())
        assertTrue(staging.mkdir())
        assertTrue(emptyExisting.mkdir())
        assertTrue(emptyStaging.mkdir())
        val canary = File(existing, "unowned.txt").apply { writeText("must-survive") }
        try {
            // Exercise both non-empty and empty existing destinations. On POSIX, rename
            // may replace an empty directory unless the explicit ownership guard rejects it.
            assertThrows(IllegalStateException::class.java) {
                publishFixtureRoot(staging, existing)
            }
            assertTrue("Pre-existing fixture canary must survive setup collision", canary.isFile)
            assertTrue("Failed publication must leave the pre-existing root intact", existing.isDirectory)
            assertTrue("The staging directory remains available for owned failure cleanup", staging.isDirectory)
            assertThrows(IllegalStateException::class.java) {
                publishFixtureRoot(emptyStaging, emptyExisting)
            }
            assertTrue("Empty pre-existing destination must not be replaced", emptyExisting.isDirectory)
            assertTrue("Staging must remain after rejected empty-destination publication", emptyStaging.isDirectory)
            assertTrue(emptyExisting.list().isNullOrEmpty())
        } finally {
            deleteTreeWithoutFollowingLinks(staging.toPath())
            deleteTreeWithoutFollowingLinks(existing.toPath())
            deleteTreeWithoutFollowingLinks(emptyStaging.toPath())
            deleteTreeWithoutFollowingLinks(emptyExisting.toPath())
        }
    }

    @Test
    fun orphanCleanupReclaimsSecondaryAliasesOnlyUnderPrimaryFixtureOwnership() {
        val orphanRunId = UUID.randomUUID().toString()
        val primary = "glafira_test_rollback_" + orphanRunId.replace("-", "")
        val second = primary + "_second"
        val third = primary + "_third"
        val root = File(appContext.cacheDir, "glafira-backup-test-$orphanRunId")
        val source = File(appContext.cacheDir, "orphan-alias-source-$orphanRunId").apply {
            writeText("fixture key material")
        }
        val encrypted = File(appContext.cacheDir, "orphan-alias-encrypted-$orphanRunId")
        val ciphers = listOf(
            GlafiraRollbackSnapshotCipher(primary),
            GlafiraRollbackSnapshotCipher(second),
            GlafiraRollbackSnapshotCipher(third)
        )
        try {
            check(root.mkdir())
            writeFixtureRootOwnerMarker(orphanRunId, root, primary)
            ciphers.forEachIndexed { index, cipher ->
                registerFixtureKeyAlias(cipher.keyAlias, orphanRunId)
                cipher.encrypt(source, File(encrypted.parentFile, encrypted.name + "-$index"))
            }
            assertTrue(ciphers.all { it.keyExists() })

            cleanupOwnedLeftoverRollbackFixture()

            assertTrue(ciphers.none { it.keyExists() })
            assertFalse(root.exists())
            assertTrue(ciphers.none { fixtureKeyOwnerMarker(it.keyAlias, orphanRunId).exists() })
        } finally {
            ciphers.forEach { it.deleteKey() }
            ciphers.forEach { clearFixtureKeyAliasOwner(it.keyAlias, orphanRunId) }
            check(!root.exists() || root.deleteRecursively())
            source.delete()
            File(encrypted.parentFile, encrypted.name + "-0").delete()
            File(encrypted.parentFile, encrypted.name + "-1").delete()
            File(encrypted.parentFile, encrypted.name + "-2").delete()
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
                            check(hasNoSymbolicLinkComponents(
                                marker.toPath(), testRoot.toPath()
                            ) && !Files.isSymbolicLink(marker.toPath())) {
                                "Refusing to trust a rollback owner marker through a symbolic-link path."
                            }
                            if (Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                marker.readText(Charsets.UTF_8) == runId
                            ) {
                                val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
                                val journalPath = journal.toPath().toAbsolutePath().normalize()
                                val fixtureRootPath = testRoot.toPath().toAbsolutePath().normalize()
                                check(hasNoSymbolicLinkComponents(journalPath, fixtureRootPath)) {
                                    "Refusing to inspect or clean a rollback journal through a symbolic-link path."
                                }
                                val journalExists = Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)
                                // Fixture ownership metadata is external; production recovery must never
            // interpret a test-only journal entry as disposable rollback evidence.
            val journalOwner = File(context.noBackupFilesDir, "glafira-v3-reentry-journal-owner")
                                if (primaryFailure != null && (journalExists || rollbackKeyExists())) {
                                    throw IllegalStateException(
                                        "Preserving fixture root, journal and fixture key after a failed test."
                                    )
                                }
                                if (journalExists) {
                                    check(Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS)) {
                                        "Refusing to clean a non-directory rollback journal."
                                    }
                                    check(hasNoSymbolicLinkComponents(journalOwner.toPath(), fixtureRootPath) &&
                                        Files.isRegularFile(journalOwner.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                        !Files.isSymbolicLink(journalOwner.toPath()) &&
                                        journalOwner.readText(Charsets.UTF_8) == runId
                                    ) {
                                        "Refusing to claim or delete a rollback journal without matching fixture ownership."
                                    }
                                    // Keep the ownership journal until Keystore deletion succeeds.
                                    if (rollbackKeyExists()) deleteFixtureRollbackKey()
                                    deleteTreeWithoutFollowingLinks(journalPath)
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
    fun markerPublishFailureLeavesNoActiveMarkerOrTemporaryFile() {
        val marker = rollbackOwnerMarker()
        assertFalse(marker.exists())
        val failure = assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                testRunId,
                beforePublish = { throw IOException("injected before temporary marker write") }
            )
        }
        assertEquals("injected before temporary marker write", failure.message)
        assertFalse(marker.exists())
        assertTrue(marker.parentFile?.listFiles { file -> file.name.startsWith(".${marker.name}.") }?.isEmpty() != false)
    }

    @Test
    fun markerWriteFailureRemovesOnlyTemporaryMarker() {
        val marker = rollbackOwnerMarker()
        val failure = assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                testRunId,
                writeTemporary = { output, bytes ->
                    output.write(bytes, 0, bytes.size / 2)
                    throw IOException("injected during temporary marker write")
                }
            )
        }
        assertEquals("injected during temporary marker write", failure.message)
        assertFalse("Unpublished owner marker must not appear", marker.exists())
        assertTrue("Temporary marker must be removed", marker.parentFile?.listFiles { file ->
            file.name.startsWith(".${marker.name}.")
        }?.isEmpty() != false)
    }

    @Test
    fun directorySyncFailurePreservesCompletePublishedMarker() {
        val marker = rollbackOwnerMarker()
        val failure = assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                testRunId,
                syncDirectory = { throw IOException("injected during owner-marker directory fsync") }
            )
        }
        assertEquals("injected during owner-marker directory fsync", failure.message)
        assertEquals("Published marker must remain complete for recovery", testRunId, marker.readText(Charsets.UTF_8))
        assertTrue("No temporary marker remains after atomic publication", marker.parentFile?.listFiles { file ->
            file.name.startsWith(".${marker.name}.")
        }?.isEmpty() != false)
        clearRollbackOwnerMarker(testRunId)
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
    fun recoveryUsesTheWriterRollbackKeyAliasAcrossCoordinatorInstances() = runBlocking {
        val passphrase = "writer-alias-recovery".toCharArray()
        val writerCipher = GlafiraRollbackSnapshotCipher(rollbackCipher.keyAlias + "_second")
        val readerCipher = GlafiraRollbackSnapshotCipher(rollbackCipher.keyAlias + "_third")
        registerFixtureKeyAlias(writerCipher.keyAlias, testRunId)
        registerFixtureKeyAlias(readerCipher.keyAlias, testRunId)
        val writer = GlafiraCoreBackupCoordinator(context, store, writerCipher, fixtureRuntimeHooks)
        val reader = GlafiraCoreBackupCoordinator(context, store, readerCipher, fixtureRuntimeHooks)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        var recoverySucceeded = false
        try {
            store.enqueue(task("writer-alias-before"))
            writer.prepareRollback(passphrase)
            assertEquals(writerCipher.keyAlias, File(journal, "rollback-key-alias").readText(Charsets.UTF_8))
            assertTrue(writerCipher.keyExists())
            val readerKeyCanary = File(context.cacheDir, "reader-key-canary-$testRunId").apply {
                writeText("reader-key-must-survive")
            }
            readerCipher.encrypt(readerKeyCanary, File(context.cacheDir, "reader-key-canary-$testRunId.enc"))
            assertTrue("The reader key exists before cross-coordinator recovery", readerCipher.keyExists())
            store.enqueue(task("writer-alias-after"))

            reader.recover(passphrase)
            recoverySucceeded = true

            assertTrue("The snapshot created by the writer coordinator is restored",
                store.getTask("writer-alias-before") != null)
            assertNull("Changes after rollback preparation are rolled back",
                store.getTask("writer-alias-after"))
            assertFalse("Recovery deletes the writer's key, not an unrelated reader key",
                writerCipher.keyExists())
            assertTrue("Recovery must preserve the unrelated reader key", readerCipher.keyExists())
            assertFalse(journal.exists())
        } finally {
            // If recovery failed with a journal still present, retain the writer key and
            // all ownership markers so the failure can be inspected and retried.
            if (recoverySucceeded && !journal.exists()) {
                writerCipher.deleteKey()
                readerCipher.deleteKey()
                clearFixtureKeyAliasOwner(writerCipher.keyAlias, testRunId)
                clearFixtureKeyAliasOwner(readerCipher.keyAlias, testRunId)
            }
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedRestoreReportsSuccessWhenJournalCleanupMustBeRetried() = runBlocking {
        store.enqueue(task("restore-cleanup-pending"))
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-committed-cleanup-pending".toCharArray()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        store.enqueue(task("created-after-cleanup-backup"))
        assertNotNull(store.getTask("created-after-cleanup-backup"))
        try {
            withOwnedRollbackKey {
                // Fail both the initial cleanup and its immediate recovery retry. The
                // durable commit is already published, so restore must report success
                // while preserving the journal for a later cleanup pass.
                fixtureRuntimeHooks.failCommittedCleanupCount = 2
                val cleanupPending = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertTrue("The result preserves completed restore verification",
                    cleanupPending.verification.fileCount > 0)
                assertTrue("Committed journal remains available for later cleanup", File(journal, "restore.committed").isFile)
                assertTrue("Rollback evidence remains while cleanup is pending", File(journal, "database.db").isFile)
                fixtureRuntimeHooks.failCommittedCleanupCount = 0
                val recoveryResult = isolatedCoordinator().recover(passphrase)
                assertEquals(GlafiraBackupRecoveryResult.COMMITTED_CLEANUP_COMPLETED, recoveryResult)
                assertFalse("A later recovery pass removes the committed journal", journal.exists())
                assertTrue("The selected archive's task remains restored", store.getTask("restore-cleanup-pending") != null)
                assertNull("A task created after the archive must remain absent after restore and recovery",
                    store.getTask("created-after-cleanup-backup"))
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
                val recoveryResult = withTimeout(MAINTENANCE_TIMEOUT_MILLIS) {
                    isolatedCoordinator().recover(passphrase)
                }
                assertEquals(GlafiraBackupRecoveryResult.ROLLBACK_COMPLETED, recoveryResult)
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
    fun isolatedBackupContextRedirectsCoordinatorPreferencesSyncIntoFixture() = runBlocking {
        val passphrase = "isolated-preferences-sync-test".toCharArray()
        val coordinator = isolatedCoordinator()
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        preferences.edit().putString("fixture", "before").commit()
        val archive = coordinator.create(passphrase)
        try {
            preferences.edit().putString("fixture", "after").commit()
            fixtureRuntimeHooks.resolvedPreferenceFiles.clear()
            coordinator.restore(archive, passphrase)
            val resolved = fixtureRuntimeHooks.resolvedPreferenceFiles.last()
            val expected = File(File(testRoot, "shared_prefs"), "glafira_prefs.xml")
            assertEquals(expected.absolutePath, resolved.absolutePath)
            assertNotEquals(
                File(appContext.applicationInfo.dataDir, "shared_prefs/glafira_prefs.xml").absolutePath,
                resolved.absolutePath
            )
        } finally {
            archive.delete()
            passphrase.fill(0.toChar())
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
    fun stagingOrphanCleanupCannotDeleteKeyForFinalRootWithJournal() = runBlocking {
        val orphanRunId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + orphanRunId.replace("-", "")
        val cipher = GlafiraRollbackSnapshotCipher(alias)
        val finalRoot = File(appContext.cacheDir, "glafira-backup-test-$orphanRunId")
        val stagingRoot = File(appContext.cacheDir, ".glafira-backup-test-staging-$orphanRunId")
        val journal = File(finalRoot, "no-backup/glafira-restore-journal")
        val source = File(context.cacheDir, "staging-orphan-key-$orphanRunId").apply {
            writeText("preserved rollback material")
        }
        try {
            check(finalRoot.mkdirs())
            check(stagingRoot.mkdir())
            writeFixtureRootOwnerMarker(orphanRunId, finalRoot, alias)
            writeFixtureRootOwnerMarker(orphanRunId, stagingRoot, alias)
            registerFixtureKeyAlias(alias, orphanRunId)
            cipher.encrypt(source, File(context.cacheDir, "staging-orphan-key-$orphanRunId.enc"))
            check(journal.mkdirs())
            File(journal, "rollback-evidence").writeText("must-remain")
            withFixtureLocks { cleanupOwnedLeftoverRollbackFixture() }
            assertTrue("The final fixture journal must remain", journal.isDirectory)
            assertEquals("must-remain", File(journal, "rollback-evidence").readText())
            assertTrue("Staging cleanup must not delete the final fixture's shared key", cipher.keyExists())
            assertFalse("Only the unowned staging directory may be reclaimed", stagingRoot.exists())
        } finally {
            cipher.deleteKey()
            clearFixtureKeyAliasOwner(alias, orphanRunId)
            if (finalRoot.exists()) deleteTreeWithoutFollowingLinks(finalRoot.toPath())
            if (stagingRoot.exists()) deleteTreeWithoutFollowingLinks(stagingRoot.toPath())
            source.delete()
            File(context.cacheDir, "staging-orphan-key-$orphanRunId.enc").delete()
        }
    }

    @Test
    fun restoreAndRollbackDoNotSyncUnchangedReadOnlyTemporaryFiles() = runBlocking {
        store.enqueue(task("readonly-retained-baseline"))
        val coordinator = isolatedCoordinator()
        val passphrase = "readonly-retained-file-test".toCharArray()
        val archive = coordinator.create(passphrase)
        val retained = File(context.filesDir, "retained.tmp")
        var primaryFailure: Throwable? = null
        try {
            retained.writeText("must-remain-readable")
            Os.chmod(retained.absolutePath, OsConstants.S_IRUSR)
            val originalMode = Os.stat(retained.absolutePath).st_mode and 0x1ff

            coordinator.restore(archive, passphrase)
            assertEquals("must-remain-readable", retained.readText())
            assertEquals(originalMode, Os.stat(retained.absolutePath).st_mode and 0x1ff)

            coordinator.prepareRollback(passphrase)
            store.enqueue(task("readonly-retained-after-marker"))
            coordinator.recover(passphrase)
            assertNull(store.getTask("readonly-retained-after-marker"))
            assertEquals("must-remain-readable", retained.readText())
            assertEquals(originalMode, Os.stat(retained.absolutePath).st_mode and 0x1ff)
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            try {
                if (retained.exists()) {
                    Os.chmod(retained.absolutePath, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
                    check(!retained.exists() || retained.delete()) { "Could not remove read-only test fixture." }
                }
            } catch (cleanup: Throwable) {
                cleanupFailure = cleanup
            }
            try {
                check(!archive.exists() || archive.delete()) { "Could not remove backup archive fixture." }
            } catch (cleanup: Throwable) {
                val primary = cleanupFailure
                if (primary != null) primary.addSuppressed(cleanup) else cleanupFailure = cleanup
            }
            passphrase.fill(0.toChar())
            cleanupFailure?.let { cleanup ->
                if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
            }
        }
    }

    @Test
    fun committedCleanupNeverDeletesKeyThroughSymlinkedPendingMarker() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val committed = File(journal, "restore.committed").apply {
            writeText("GLAFIRA_RESTORE_COMMITTED_V1")
        }
        val pending = File(journal, "restore.pending")
        val missingTarget = File(context.cacheDir, "missing-pending-marker-target-$testRunId")
        val source = File(context.cacheDir, "pending-marker-key-$testRunId").apply {
            writeText("unrelated key material")
        }
        val encrypted = File(context.cacheDir, "pending-marker-key-$testRunId.enc")
        val safetyArchive = File(journal, "files.glb").apply { writeText("must-remain") }
        val safetyDatabase = File(journal, "database.db").apply { writeText("must-remain") }
        val aliasMarker = File(journal, "rollback-key-alias").apply {
            writeText(rollbackCipher.keyAlias, Charsets.UTF_8)
        }
        try {
            rollbackCipher.encrypt(source, encrypted)
            Files.createSymbolicLink(pending.toPath(), missingTarget.toPath())
            assertThrows(IllegalStateException::class.java) {
                runBlocking { isolatedCoordinator().recover(charArrayOf()) }
            }
            assertTrue("Cleanup must not delete a key when the pending marker is redirected", rollbackCipher.keyExists())
            assertTrue(safetyArchive.isFile && safetyDatabase.isFile)
            assertTrue(aliasMarker.isFile && aliasMarker.readText(Charsets.UTF_8) == rollbackCipher.keyAlias)
            assertTrue(committed.isFile && Files.isSymbolicLink(pending.toPath()))
        } finally {
            if (Files.isSymbolicLink(pending.toPath())) Files.delete(pending.toPath())
            if (journal.exists()) check(journal.deleteRecursively())
            rollbackCipher.deleteKey()
            source.delete()
            encrypted.delete()
        }
    }

    @Test
    fun symlinkedJournalRootIsRejectedBeforeAnyRecoveryCleanup() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val target = File(context.cacheDir, "journal-root-target-$testRunId").apply { check(mkdirs()) }
        val committed = File(target, "restore.committed").apply {
            writeText("GLAFIRA_RESTORE_COMMITTED_V1")
        }
        val pending = File(target, "restore.pending").apply {
            writeText("GLAFIRA_RESTORE_ROLLBACK_V3")
        }
        val safetyArchive = File(target, "files.glb").apply { writeText("archive-canary") }
        val safetyDatabase = File(target, "database.db").apply { writeText("database-canary") }
        val aliasMarker = File(target, "rollback-key-alias").apply { writeText(rollbackCipher.keyAlias) }
        val keySource = File(context.cacheDir, "journal-root-key-$testRunId").apply { writeText("fixture key canary") }
        val encryptedKey = File(context.cacheDir, "journal-root-key-$testRunId.enc")
        try {
            rollbackCipher.encrypt(keySource, encryptedKey)
            Files.createSymbolicLink(journal.toPath(), target.toPath())
            assertTrue("A symlinked journal root must keep Core blocked",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertFalse("A symlinked root must not enable passwordless cleanup",
                GlafiraCoreBackupCoordinator.hasCommittedRestoreCleanup(context))
            assertThrows(IllegalStateException::class.java) {
                runBlocking { isolatedCoordinator().recover(charArrayOf()) }
            }
            assertEquals("archive-canary", safetyArchive.readText())
            assertEquals("database-canary", safetyDatabase.readText())
            assertTrue(committed.isFile && pending.isFile && aliasMarker.isFile)
            assertTrue("Root symlink rejection must preserve the journal-owned rollback key", rollbackCipher.keyExists())
        } finally {
            if (Files.isSymbolicLink(journal.toPath())) Files.delete(journal.toPath())
            check(target.deleteRecursively())
            rollbackCipher.deleteKey()
            clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, testRunId)
            keySource.delete()
            encryptedKey.delete()
        }
    }

    @Test
    fun danglingCommittedMarkerRemainsFailClosedRecoveryEvidence() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val committed = File(journal, "restore.committed")
        val missingTarget = File(context.cacheDir, "missing-committed-marker-target-$testRunId")
        try {
            Files.createSymbolicLink(committed.toPath(), missingTarget.toPath())
            assertTrue("A dangling committed-marker symlink must keep Core blocked",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertFalse("A symlink is not a valid passwordless cleanup marker",
                GlafiraCoreBackupCoordinator.hasCommittedRestoreCleanup(context))
            assertThrows(IllegalStateException::class.java) {
                runBlocking { isolatedCoordinator().recover(charArrayOf()) }
            }
            assertTrue("Recovery must preserve unsafe marker evidence", Files.isSymbolicLink(committed.toPath()))
        } finally {
            if (Files.isSymbolicLink(committed.toPath())) Files.delete(committed.toPath())
            if (journal.exists()) check(journal.deleteRecursively())
        }
    }

    @Test
    fun committedRecoveryRejectsReadableV3PendingMarkerSymlink() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val committed = File(journal, "restore.committed").apply {
            writeText("GLAFIRA_RESTORE_COMMITTED_V1")
        }
        val pending = File(journal, "restore.pending")
        val pendingTarget = File(context.cacheDir, "readable-v3-pending-target-$testRunId").apply {
            writeText("GLAFIRA_RESTORE_ROLLBACK_V3")
        }
        val aliasMarker = File(journal, "rollback-key-alias").apply { writeText(rollbackCipher.keyAlias) }
        val source = File(context.cacheDir, "readable-v3-key-$testRunId").apply { writeText("unrelated rollback key") }
        val encrypted = File(context.cacheDir, "readable-v3-key-$testRunId.enc")
        val safetyArchive = File(journal, "files.glb").apply { writeText("archive-canary") }
        val safetyDatabase = File(journal, "database.db").apply { writeText("database-canary") }
        try {
            rollbackCipher.encrypt(source, encrypted)
            Files.createSymbolicLink(pending.toPath(), pendingTarget.toPath())

            assertThrows(IllegalStateException::class.java) {
                runBlocking { isolatedCoordinator().recover(charArrayOf()) }
            }
            assertTrue("A readable V3 target must not authorize a symlinked pending marker", Files.isSymbolicLink(pending.toPath()))
            assertEquals("GLAFIRA_RESTORE_ROLLBACK_V3", pendingTarget.readText())
            assertTrue(aliasMarker.isFile && committed.isFile)
            assertTrue(safetyArchive.isFile && safetyDatabase.isFile)
            assertTrue("Rejected marker symlink must preserve the journal-owned rollback key", rollbackCipher.keyExists())
        } finally {
            if (Files.isSymbolicLink(pending.toPath())) Files.delete(pending.toPath())
            if (journal.exists()) deleteTreeWithoutFollowingLinks(journal.toPath())
            rollbackCipher.deleteKey()
            clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, testRunId)
            source.delete()
            encrypted.delete()
            pendingTarget.delete()
        }
    }

    @Test
    fun committedCleanupRejectsJournalAliasNotOwnedByCurrentCore() = runBlocking {
        val unrelatedRunId = UUID.randomUUID().toString()
        val unrelatedAlias = "glafira_test_rollback_" + unrelatedRunId.replace("-", "")
        val unrelatedCipher = GlafiraRollbackSnapshotCipher(unrelatedAlias)
        val source = File(context.cacheDir, "unrelated-rollback-key-$testRunId").apply {
            writeText("must-not-be-deleted")
        }
        val encrypted = File(context.cacheDir, "unrelated-rollback-key-$testRunId.enc")
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V3") }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val aliasMarker = File(journal, "rollback-key-alias").apply { writeText(unrelatedAlias) }
        val safetyArchive = File(journal, "files.glb").apply { writeText("archive-canary") }
        val safetyDatabase = File(journal, "database.db").apply { writeText("database-canary") }
        try {
            unrelatedCipher.encrypt(source, encrypted)
            registerFixtureKeyAlias(unrelatedAlias, unrelatedRunId)

            assertThrows(IOException::class.java) {
                runBlocking { isolatedCoordinator().recover(charArrayOf()) }
            }
            assertTrue("An alias outside the active Core identity must not be deleted", unrelatedCipher.keyExists())
            assertTrue(pending.isFile && committed.isFile && aliasMarker.isFile)
            assertTrue(safetyArchive.isFile && safetyDatabase.isFile)
        } finally {
            if (journal.exists()) deleteTreeWithoutFollowingLinks(journal.toPath())
            unrelatedCipher.deleteKey()
            clearFixtureKeyAliasOwner(unrelatedAlias, unrelatedRunId)
            source.delete()
            encrypted.delete()
        }
    }

    @Test
    fun committedV2JournalCleanupNeverDeletesInjectedRollbackKey() = runBlocking {
        val source = File(context.cacheDir, "v2-key-preservation-$testRunId").apply {
            writeText("independent rollback key")
        }
        val encrypted = File(context.cacheDir, "v2-key-preservation-$testRunId.enc")
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V2") }
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val injectedAliasMarker = File(journal, "rollback-key-alias").apply { writeText(rollbackCipher.keyAlias) }
        File(journal, "database.db").writeText("legacy plaintext placeholder")
        File(journal, "files.glb").writeText("legacy archive placeholder")
        val plaintextSnapshotDirectory = File(context.filesDir, ".glafira-core-snapshot").apply { check(mkdirs()) }
        File(plaintextSnapshotDirectory, "core-portable-v2.json").writeText("decrypted-sensitive-fixture")
        try {
            rollbackCipher.encrypt(source, encrypted)
            assertTrue(rollbackCipher.keyExists())
            assertTrue("A committed journal can be cleaned without a passphrase",
                GlafiraCoreBackupCoordinator.hasCommittedRestoreCleanup(context))
            val recoveryResult = isolatedCoordinator().recover(charArrayOf())
            assertEquals(GlafiraBackupRecoveryResult.COMMITTED_CLEANUP_COMPLETED, recoveryResult)
            assertFalse(GlafiraCoreBackupCoordinator.hasCommittedRestoreCleanup(context))
            assertTrue("A plaintext V2 journal must not delete the injected coordinator key", rollbackCipher.keyExists())
            assertFalse("Committed recovery must remove the decrypted Core snapshot", plaintextSnapshotDirectory.exists())
            assertFalse(pending.exists())
            assertFalse(committed.exists())
            assertFalse(injectedAliasMarker.exists())
            assertFalse(journal.exists())
        } finally {
            rollbackCipher.deleteKey()
            clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, testRunId)
            source.delete()
            encrypted.delete()
        }
    }

    @Test
    fun incompleteRollbackStagingIsNotPublishedAsRecoveryJournal() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = "incomplete-rollback-staging-test".toCharArray()
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val orphanStaging = File(
            context.noBackupFilesDir,
            ".glafira-restore-journal.staging-interrupted-$testRunId"
        )
        var primaryFailure: Throwable? = null
        try {
            withOwnedRollbackKey {
                check(orphanStaging.mkdir())
                File(orphanStaging, "database.db").writeText("partial encrypted snapshot")

                assertFalse("An unpublished staging directory is not an active restore journal",
                    GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
                assertEquals(
                    GlafiraBackupRecoveryResult.NO_RECOVERY_NEEDED,
                    coordinator.recover(passphrase)
                )

                coordinator.prepareRollback(passphrase)
                assertTrue("The live journal appears only after all staged files are complete",
                    File(journal, "restore.pending").isFile)
                assertTrue(File(journal, "database.db").isFile && File(journal, "files.glb").isFile)
                assertEquals(
                    GlafiraBackupRecoveryResult.ROLLBACK_COMPLETED,
                    coordinator.recover(passphrase)
                )
                assertFalse("Successful recovery removes the atomically published journal", journal.exists())
            }
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            if (journal.exists()) {
                try {
                    coordinator.recover(passphrase)
                } catch (cleanup: Throwable) {
                    if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
                }
            }
            if (orphanStaging.exists()) deleteTreeWithoutFollowingLinks(orphanStaging.toPath())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun firstCommittedMarkerDirectoryFsyncFailureIsReconfirmedBeforeRestoreSuccess() = runBlocking {
        store.enqueue(task("first-commit-fsync-baseline"))
        val coordinator = isolatedCoordinator()
        val passphrase = "first-commit-fsync-test".toCharArray()
        val archive = coordinator.create(passphrase)
        try {
            fixtureRuntimeHooks.commitMarkerDirectorySyncAttempts = 0
            fixtureRuntimeHooks.failCommitMarkerDirectorySyncOnce = true

            val verification = coordinator.restore(archive, passphrase)

            assertNotNull(verification)
            assertEquals(
                "The failed publication fsync must be followed by one successful recovery fsync",
                2,
                fixtureRuntimeHooks.commitMarkerDirectorySyncAttempts
            )
            assertFalse("Recovery must re-fsync and remove the committed marker before success",
                GlafiraCoreBackupCoordinator.hasCommittedRestoreCleanup(context))
            assertFalse("No interrupted restore may remain after the re-confirmed commit",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun firstCommitFsyncFailureFollowedByCleanupFailureReportsCommittedRestore() = runBlocking {
        store.enqueue(task("first-fsync-cleanup-pending"))
        val coordinator = isolatedCoordinator()
        val passphrase = "first-fsync-cleanup-pending-test".toCharArray()
        val archive = coordinator.create(passphrase)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            fixtureRuntimeHooks.commitMarkerDirectorySyncAttempts = 0
            fixtureRuntimeHooks.failCommitMarkerDirectorySyncOnce = true
            fixtureRuntimeHooks.failCommittedCleanupOnce = true

            val cleanupPending = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                runBlocking { coordinator.restore(archive, passphrase) }
            }

            assertTrue("The verified restore result survives the failed cleanup retry",
                cleanupPending.verification.fileCount > 0)
            assertEquals("The first marker fsync failed and recovery retried it",
                2, fixtureRuntimeHooks.commitMarkerDirectorySyncAttempts)
            assertTrue("The durable commit marker remains for recovery",
                File(journal, "restore.committed").isFile)
            assertTrue("Rollback evidence remains until committed cleanup finishes",
                File(journal, "database.db").isFile)

            fixtureRuntimeHooks.failCommittedCleanupOnce = false
            assertEquals(
                GlafiraBackupRecoveryResult.COMMITTED_CLEANUP_COMPLETED,
                isolatedCoordinator().recover(passphrase)
            )
            assertFalse("A later recovery pass removes the committed journal", journal.exists())
        } finally {
            fixtureRuntimeHooks.failCommitMarkerDirectorySyncOnce = false
            fixtureRuntimeHooks.failCommittedCleanupOnce = false
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedVerificationPlaintextIsRemovedAfterProcessDeath() = runBlocking {
        val stale = File(
            context.cacheDir,
            "glafira-committed-rollback-verify-interrupted-$testRunId.tmp"
        ).apply { writeText("plaintext rollback database") }
        val passphrase = "committed-verification-temp-cleanup".toCharArray()
        try {
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertEquals(
                GlafiraBackupRecoveryResult.NO_RECOVERY_NEEDED,
                isolatedCoordinator().recover(passphrase)
            )
            assertFalse("Committed verification plaintext must be swept on recovery", stale.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            stale.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun markerlessJournalPreservesUnknownDataAndRetriesEmptyDirectoryRemoval() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val unknown = File(journal.apply { check(mkdirs()) }, "unrecognized-evidence.bin")
            .apply { writeText("preserve-unrecognized-recovery-evidence") }
        val passphrase = "markerless-journal-cleanup".toCharArray()
        try {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { isolatedCoordinator().recover(passphrase) }
            }
            assertTrue("Unknown markerless journal evidence must be preserved", unknown.isFile)
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))

            assertTrue(unknown.delete())
            assertEquals(
                GlafiraBackupRecoveryResult.NO_RECOVERY_NEEDED,
                isolatedCoordinator().recover(passphrase)
            )
            assertFalse("Empty markerless journal is removed durably", journal.exists())
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            if (unknown.exists()) unknown.delete()
            if (journal.exists() && journal.listFiles().orEmpty().isEmpty()) journal.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun abandonedRollbackStagingIsReclaimedBeforeNewJournalPublication() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = "abandoned-rollback-staging-cleanup".toCharArray()
        val staging = File(
            context.noBackupFilesDir,
            ".glafira-restore-journal.staging-abandoned-$testRunId"
        )
        try {
            assertTrue(staging.mkdir())
            File(staging, "database.db").writeText("partial encrypted snapshot")
            coordinator.prepareRollback(passphrase)
            assertFalse("Abandoned staging directory must be removed before publication", staging.exists())
            assertTrue(File(context.noBackupFilesDir, "glafira-restore-journal/restore.pending").isFile)
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertEquals(
                GlafiraBackupRecoveryResult.ROLLBACK_COMPLETED,
                coordinator.recover(passphrase)
            )
        } finally {
            if (staging.exists()) deleteTreeWithoutFollowingLinks(staging.toPath())
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun committedJournalCleanupCanBeReenteredWithoutRollbackKey() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V3") }
        File(journal, "rollback-key-alias").writeText(rollbackCipher.keyAlias)
        val committed = File(journal, "restore.committed").apply { writeText("GLAFIRA_RESTORE_COMMITTED_V1") }
        val database = File(journal, "database.db").apply { writeText("encrypted-fixture-placeholder") }
        val archive = File(journal, "files.glb").apply { writeText("encrypted-fixture-placeholder") }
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

            isolatedCoordinator().recover(passphrase)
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
}
