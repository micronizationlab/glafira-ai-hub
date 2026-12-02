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
import java.nio.file.StandardOpenOption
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
    private var fixtureLifetimeLease: AutoCloseable? = null
    private class FixtureBackupRuntimeHooks : GlafiraBackupRuntimeHooks {
        var failCommittedCleanupOnce = false
        var failCommittedCleanupCount = 0
        var pauseCount = 0
        var pauseActive = false
        var snapshotExportObservedWhilePaused = false
        var failCommittedMarkerDirectorySyncOnce = false
        override suspend fun <T> withPaused(block: () -> T): T {
            pauseCount++
            pauseActive = true
            return try { block() } finally { pauseActive = false }
        }
        override fun beforePortableSnapshotExport() {
            snapshotExportObservedWhilePaused = pauseActive
        }
        override fun afterCommittedMarkerRename() {
            if (failCommittedMarkerDirectorySyncOnce) {
                failCommittedMarkerDirectorySyncOnce = false
                throw IOException("injected committed-marker directory sync failure")
            }
        }
        val pauseContexts = mutableListOf<Context>()
        override fun pauseForRestore(context: Context) { pauseContexts += context }
        override fun safePreferencesFile(context: Context): File =
            (context as IsolatedBackupTestContext).fixturePreferenceFile("glafira_prefs")
        override fun beforeCommittedJournalCleanup() {
            if (failCommittedCleanupOnce || failCommittedCleanupCount > 0) {
                failCommittedCleanupOnce = false
                if (failCommittedCleanupCount > 0) failCommittedCleanupCount--
                throw IOException("injected interruption before committed journal cleanup")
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
            fixtureRuntimeHooks.pauseActive = false
            fixtureRuntimeHooks.snapshotExportObservedWhilePaused = false
            fixtureRuntimeHooks.failCommittedMarkerDirectorySyncOnce = false
            val aliasSuffix = testRunId.replace("-", "")
            rollbackCipher = GlafiraRollbackSnapshotCipher("glafira_test_rollback_$aliasSuffix")
            check(rollbackCipher.keyAlias != GlafiraRollbackSnapshotCipher.PRODUCTION_KEY_ALIAS)
            val fixtureContainer = ensureFixtureRootContainer()
            fixtureStagingRoot = File(fixtureContainer, ".glafira-backup-test-staging-$testRunId")
            testRoot = File(fixtureContainer, "glafira-backup-test-$testRunId")
            check(!testRoot.exists() && !Files.isSymbolicLink(testRoot.toPath())) {
                "Refusing to replace an existing backup fixture root."
            }
            check(!fixtureStagingRoot.exists() && !Files.isSymbolicLink(fixtureStagingRoot.toPath())) {
                "Refusing to replace an existing backup fixture staging root."
            }
            // Publish external alias ownership before creating either staging or final root.
            // The external alias marker permits key ownership recovery after process death;
            // the directory itself is reclaimed only when its internal owner marker is valid.
            registerFixtureKeyAlias(rollbackCipher.keyAlias, testRunId)
            check(fixtureStagingRoot.mkdir()) { "Could not exclusively create backup fixture staging root." }
            createdFixtureStagingRoot = true
            writeFixtureRootOwnerMarker(testRunId, fixtureStagingRoot, rollbackCipher.keyAlias)
            check(fixtureStagingRoot.renameTo(testRoot)) { "Could not atomically publish the owned backup fixture directory." }
            createdFixtureStagingRoot = false
            createdFixtureRoot = true
            syncMarkerDirectory(fixtureContainer)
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
                    val noBackupDirectory = File(testRoot, "no-backup")
                    val fixtureJournal = File(noBackupDirectory, "glafira-restore-journal")
                    check(
                        !Files.isSymbolicLink(noBackupDirectory.toPath()) &&
                            (!existsNoFollowOrFail(noBackupDirectory.toPath()) ||
                                Files.isDirectory(noBackupDirectory.toPath(), LinkOption.NOFOLLOW_LINKS)) &&
                            !Files.isSymbolicLink(installationMarker.toPath()) &&
                            !Files.isSymbolicLink(fixtureJournal.toPath()) &&
                            !existsNoFollowOrFail(installationMarker.toPath()) &&
                            !existsNoFollowOrFail(fixtureJournal.toPath())
                    ) {
                        "Preserving fixture root because rollback ownership/recovery evidence or unsafe path components remain."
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
        check(fixtureLifetimeLease == null) { "Backup fixture lifetime lock is already held." }
        fixtureLifetimeLease = BackupFixtureLifetimeLock.acquire(appContext.noBackupFilesDir)
    }

    private fun releaseFixtureLifetimeLock() {
        val lease = fixtureLifetimeLease
        fixtureLifetimeLease = null
        lease?.close()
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
                val active = try {
                    workManager.getWorkInfosForUniqueWork(uniqueName)
                        .get(10, java.util.concurrent.TimeUnit.SECONDS)
                        .filterNot { it.state.isFinished }
                } catch (timeout: java.util.concurrent.TimeoutException) {
                    org.junit.Assume.assumeNoException(
                        "Skip isolated backup test because WorkManager query timed out: $uniqueName",
                        timeout
                    )
                    emptyList()
                } catch (failure: java.util.concurrent.ExecutionException) {
                    org.junit.Assume.assumeNoException(
                        "Skip isolated backup test because WorkManager query failed: $uniqueName",
                        failure
                    )
                    emptyList()
                }
                org.junit.Assume.assumeTrue(
                    "Skip isolated backup test while app-owned Core work is active: $uniqueName",
                    active.isEmpty()
                )
            }
    }

    private class IsolatedBackupTestContext(base: Context, private val root: File) : ContextWrapper(base) {
        private val databases = File(root, "databases").apply { mkdirs() }
        private val files = File(root, "files").apply { mkdirs() }
        private val noBackup = File(root, "no-backup").apply { mkdirs() }
        private val cache = File(root, "cache").apply { mkdirs() }
        private val sharedPreferencesDirectory = File(root, "shared_prefs")
        private val preferences = linkedMapOf<String, FixtureSharedPreferences>()
        fun fixturePreferenceFile(name: String): File =
            fixturePreferenceFile(sharedPreferencesDirectory, name)
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(databases, name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, errorHandler: android.database.DatabaseErrorHandler?) =
            android.database.sqlite.SQLiteDatabase.openDatabase(
                getDatabasePath(name).absolutePath, factory, android.database.sqlite.SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler
            )
        override fun deleteDatabase(name: String): Boolean = getDatabasePath(name).delete()
        override fun databaseList(): Array<String> = databases.list() ?: emptyArray()
        override fun getFilesDir(): File = files
        override fun getNoBackupFilesDir(): File = noBackup
        override fun getCacheDir(): File = cache
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            synchronized(preferences) {
                preferences.getOrPut(name) { FixtureSharedPreferences(fixturePreferenceFile(name)) }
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

    // Use a no-follow attribute read so dangling links count as present, while a truly
    // absent path is the only state treated as safe to reclaim.
    private fun existsNoFollowOrFail(path: Path): Boolean = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        true
    } catch (_: java.nio.file.NoSuchFileException) {
        false
    }

    private fun rollbackOwnerMarker(runId: String? = null): File {
        val name = if (runId == null || runId == testRunId) {
            "glafira-backup-instrumentation-owner"
        } else {
            "glafira-backup-instrumentation-owner-$runId"
        }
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
        check(!Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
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
        check(root.parentFile?.canonicalFile == ensureFixtureRootContainer().canonicalFile) {
            "Refusing to clean a fixture path outside the verified test-owned container."
        }
        check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        deleteTreeWithoutFollowingLinks(root.toPath())
        if (::rollbackCipher.isInitialized && rollbackCipher.keyExists()) rollbackCipher.deleteKey()
        if (::rollbackCipher.isInitialized) clearFixtureKeyAliasOwner(rollbackCipher.keyAlias, runId)
        syncMarkerDirectory(checkNotNull(root.parentFile))
    }

    private fun fixtureRootOwnerMarker(root: File): File = File(root, "fixture.owner")

    private fun writeFixtureRootOwnerMarker(runId: String, root: File, alias: String) {
        val marker = fixtureRootOwnerMarker(root)
        check(marker.createNewFile()) { "Fixture root ownership marker already exists." }
        try {
            FileOutputStream(marker, false).use { output ->
                output.write("$runId\n$alias".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            syncMarkerDirectory(root)
        } catch (error: Throwable) {
            if (marker.exists()) marker.delete()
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
        check(root.parentFile?.canonicalFile == ensureFixtureRootContainer().canonicalFile) {
            "Fixture root escaped the verified test-owned container."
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

    private fun fixtureRootContainer(): File =
        File(appContext.cacheDir, "glafira-backup-test-fixtures")

    private fun ensureFixtureRootContainer(): File = ensureOwnedTestDirectory(
        parent = appContext.cacheDir,
        directoryName = "glafira-backup-test-fixtures",
        ownerValue = "GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1",
        reservationName = ".glafira-backup-test-fixtures.reservation"
    )

    /**
     * Publish shared test containers through a durable sibling reservation. Recovery reclaims
     * staging only when a post-mkdir owner marker proves exclusive creation; ambiguous paths
     * without that evidence are preserved for inspection.
     */
    private fun ensureOwnedTestDirectory(
        parent: File,
        directoryName: String,
        ownerValue: String,
        reservationName: String
    ): File = BackupFixtureDirectoryOwnership.ensureOwnedTestDirectory(
        parent,
        directoryName,
        ownerValue,
        reservationName
    )

    private fun fixtureKeyOwnerDirectory(): File =
        File(appContext.noBackupFilesDir, "glafira-backup-test-key-owners")

    private fun ensureFixtureKeyOwnerDirectory(): File = ensureOwnedTestDirectory(
        parent = appContext.noBackupFilesDir,
        directoryName = "glafira-backup-test-key-owners",
        ownerValue = "GLAFIRA_BACKUP_TEST_KEY_OWNERS_V1",
        reservationName = ".glafira-backup-test-key-owners.reservation"
    )

    private fun fixtureKeyOwnerMarker(alias: String, runId: String): File {
        val expected = "glafira_test_rollback_" + runId.replace("-", "")
        val kind = when (alias) {
            expected -> "primary"
            expected + "_second" -> "second"
            expected + "_third" -> "third"
            else -> error("Alias is not owned by this fixture run.")
        }
        return File(ensureFixtureKeyOwnerDirectory(), "glafira-test-key-owner-$runId-$kind")
    }

    private fun registerFixtureKeyAlias(alias: String, runId: String) {
        val expected = "glafira_test_rollback_" + runId.replace("-", "")
        require(alias == expected || alias == expected + "_second" || alias == expected + "_third") {
            "Only this run's uniquely scoped fixture aliases may be registered."
        }
        check(!GlafiraRollbackSnapshotCipher(alias).keyExists()) {
            "Refusing to claim a fixture alias that already exists in Android Keystore."
        }
        val marker = fixtureKeyOwnerMarker(alias, runId)
        check(!marker.exists()) { "Fixture key ownership marker already exists." }
        val temporary = File(
            checkNotNull(marker.parentFile),
            ".${marker.name}.${UUID.randomUUID()}.tmp"
        )
        try {
            FileOutputStream(temporary, false).use {
                it.write("CORE\n$alias".toByteArray(Charsets.UTF_8))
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
            val markerValue = marker.readText(Charsets.UTF_8)
            check(markerValue == "CORE\n$alias" || markerValue == alias) {
                "Refusing to clear a fixture-key owner marker for another alias or fixture type."
            }
            check(marker.delete()) { "Could not remove fixture-key owner marker." }
            syncMarkerDirectory(checkNotNull(marker.parentFile))
        }
    }

    // Reclaim only aliases whose durable owner marker proves this test created them.
    // If a matching fixture journal remains, preserve its key and recovery evidence.
    private fun cleanupOwnedLeftoverRollbackFixture() {
        check(fixtureLifetimeLease != null) {
            "Orphan fixture reclamation requires the shared lifetime lease held from setup through teardown."
        }
        val ownerDirectory = ensureFixtureKeyOwnerDirectory()
        val fixtureContainer = ensureFixtureRootContainer()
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
            val primaryAlias = "glafira_test_rollback_" + runId.replace("-", "")
            val markerLines = marker.readLines(Charsets.UTF_8)
            val fixtureType = when (markerLines.size) {
                1 -> "CORE" // legacy markers were Core-only
                2 -> markerLines[0]
                else -> return@forEach // malformed secondary records never prove ownership
            }
            val alias = markerLines.last()
            if (fixtureType != "CORE" && fixtureType != "PORTABLE") return@forEach
            val expectedAlias = when (kind) {
                "second" -> primaryAlias + "_second"
                "third" -> primaryAlias + "_third"
                else -> primaryAlias
            }
            if (alias != expectedAlias) return@forEach
            if (::testRunId.isInitialized && runId == testRunId) return@forEach

            val primaryMarker = File(ownerDirectory, "glafira-test-key-owner-$runId-primary")
            if (!primaryMarker.isFile || Files.isSymbolicLink(primaryMarker.toPath()) ||
                primaryMarker.readLines(Charsets.UTF_8).let { lines ->
                    (lines.size == 2 && lines[0] == fixtureType && lines[1] == primaryAlias) ||
                        (lines.size == 1 && fixtureType == "CORE" && lines[0] == primaryAlias)
                } == false
            ) return@forEach

            val roots = if (fixtureType == "PORTABLE") {
                listOf(File(appContext.cacheDir, "glafira-portable-snapshot-$runId"))
            } else {
                listOf(
                    File(fixtureContainer, "glafira-backup-test-$runId"),
                    File(fixtureContainer, ".glafira-backup-test-staging-$runId")
                )
            }
            var preserve = false
            roots.forEach { root ->
                if (Files.isSymbolicLink(root.toPath())) preserve = true
                else if (existsNoFollowOrFail(root.toPath())) {
                    if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        preserve = true
                        return@forEach
                    }
                    val rootOwner = fixtureRootOwnerMarker(root)
                    val rootOwnerExists = existsNoFollowOrFail(rootOwner.toPath())
                    if (fixtureType == "PORTABLE" && !rootOwnerExists) preserve = true
                    if (rootOwnerExists && (
                        !Files.isRegularFile(rootOwner.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                            rootOwner.readText(Charsets.UTF_8) != "$runId\n$primaryAlias"
                    )) preserve = true
                    val noBackup = File(root, "no-backup")
                    val journal = File(noBackup, "glafira-restore-journal")
                    val recoveryOwner = File(noBackup, "glafira-backup-instrumentation-owner")
                    if (Files.isSymbolicLink(noBackup.toPath()) ||
                        (existsNoFollowOrFail(noBackup.toPath()) &&
                            !Files.isDirectory(noBackup.toPath(), LinkOption.NOFOLLOW_LINKS)) ||
                        Files.isSymbolicLink(journal.toPath()) ||
                        Files.isSymbolicLink(recoveryOwner.toPath()) ||
                        existsNoFollowOrFail(journal.toPath()) ||
                        existsNoFollowOrFail(recoveryOwner.toPath())
                    ) preserve = true
                }
            }
            if (preserve) return@forEach

            // Each alias is reclaimed only from its own verified marker. A fixture root
            // without a valid internal owner marker is preserved for inspection, even when
            // its parent container is test-owned.
            GlafiraRollbackSnapshotCipher(alias).deleteKey()
            if (fixtureType == "PORTABLE") {
                roots.forEach { root ->
                    if (Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isSymbolicLink(root.toPath())
                    ) deleteTreeWithoutFollowingLinks(root.toPath())
                }
            }
            val otherAliasMarkersRemain = ownerDirectory.listFiles { candidate ->
                candidate.name.startsWith("glafira-test-key-owner-$runId-") && candidate != marker &&
                    Files.isRegularFile(candidate.toPath(), LinkOption.NOFOLLOW_LINKS)
            }.orEmpty().isNotEmpty()
            if (kind != "primary" || !otherAliasMarkersRemain) {
                check(marker.delete()) { "Could not remove stale fixture-key owner marker." }
                syncMarkerDirectory(ownerDirectory)
            }
        }

        // Inspect canonical fixture roots inside the verified test-owned container.
        // Roots left by a crash before fixture.owner publication are preserved for inspection.
        fixtureContainer.listFiles().orEmpty().forEach { root ->
            val stagingMatch = Regex("""\.glafira-backup-test-staging-([0-9a-f-]{36})""").matchEntire(root.name)
            val finalMatch = Regex("""glafira-backup-test-([0-9a-f-]{36})""").matchEntire(root.name)
            val runId = stagingMatch?.groupValues?.get(1) ?: finalMatch?.groupValues?.get(1) ?: return@forEach
            val parsed = try { UUID.fromString(runId) } catch (_: IllegalArgumentException) { null }
            if (parsed == null || parsed.toString() != runId) return@forEach
            if (::testRunId.isInitialized && runId == testRunId) return@forEach
            if (Files.isSymbolicLink(root.toPath()) ||
                !Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) return@forEach
            val rootOwner = fixtureRootOwnerMarker(root)
            val primaryAlias = "glafira_test_rollback_" + runId.replace("-", "")
            // Neither a final nor a staging root is reclaimed from its name alone.
            // A crash before owner-record publication leaves an ambiguous root that this
            // sweep deliberately preserves for manual inspection.
            if (!existsNoFollowOrFail(rootOwner.toPath())) return@forEach
            if (existsNoFollowOrFail(rootOwner.toPath()) && (
                !Files.isRegularFile(rootOwner.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    rootOwner.readText(Charsets.UTF_8) != "$runId\n$primaryAlias"
            )) return@forEach
            val noBackup = File(root, "no-backup")
            val journal = File(noBackup, "glafira-restore-journal")
            val recoveryOwner = File(noBackup, "glafira-backup-instrumentation-owner")
            if (Files.isSymbolicLink(noBackup.toPath()) ||
                (existsNoFollowOrFail(noBackup.toPath()) &&
                    !Files.isDirectory(noBackup.toPath(), LinkOption.NOFOLLOW_LINKS)) ||
                Files.isSymbolicLink(journal.toPath()) ||
                Files.isSymbolicLink(recoveryOwner.toPath()) ||
                existsNoFollowOrFail(journal.toPath()) ||
                existsNoFollowOrFail(recoveryOwner.toPath())
            ) return@forEach
            if (ownerDirectory.listFiles { it ->
                    it.name.startsWith("glafira-test-key-owner-$runId-")
                }.orEmpty().isNotEmpty()
            ) return@forEach
            deleteTreeWithoutFollowingLinks(root.toPath())
            syncMarkerDirectory(fixtureContainer)
        }
    }

    @Test
    fun portableFixtureJournalPreservesItsTypedRollbackKeyOwner() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val root = File(appContext.cacheDir, "glafira-portable-snapshot-$runId")
        assertTrue(root.mkdirs())
        writeFixtureRootOwnerMarker(runId, root, alias)
        val journal = File(root, "no-backup/glafira-restore-journal")
        assertTrue(journal.mkdirs())
        val marker = File(ensureFixtureKeyOwnerDirectory(), "glafira-test-key-owner-$runId-primary")
        val cipher = GlafiraRollbackSnapshotCipher(alias)
        marker.writeText("PORTABLE\n$alias")
        val source = File(root, "source.db").apply { writeText("portable-journal-rollback-canary") }
        val encrypted = File(root, "rollback.db.enc")
        try {
            cipher.encrypt(source, encrypted)
            cleanupOwnedLeftoverRollbackFixture()
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertTrue("A portable restore journal must retain its matching rollback key",
                keyStore.containsAlias(alias))
            assertTrue("The portable typed owner marker must remain while recovery is pending", marker.isFile)
        } finally {
            cipher.deleteKey()
            if (marker.exists()) marker.delete()
            deleteTreeWithoutFollowingLinks(root.toPath())
        }
    }

    @Test
    fun orphanSweepPreservesRegularFileAtFixtureRootWithoutProbingChildren() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val ownerDirectory = ensureFixtureKeyOwnerDirectory()
        val marker = File(ownerDirectory, "glafira-test-key-owner-$runId-primary").apply { writeText(alias) }
        val root = File(ensureFixtureRootContainer(), "glafira-backup-test-$runId").apply { writeText("not-a-directory") }
        try {
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("A regular file at a fixture root is preserved for inspection", root.isFile)
            assertTrue("The owner marker is preserved when the root is not a directory", marker.isFile)
        } finally {
            root.delete()
            marker.delete()
            syncMarkerDirectory(ownerDirectory)
        }
    }

    @Test
    fun orphanSweepPreservesFinalFixtureDirectoryWithoutOwnerRecord() {
        val runId = UUID.randomUUID().toString()
        val root = File(ensureFixtureRootContainer(), "glafira-backup-test-$runId")
        assertTrue(root.mkdir())
        val payload = File(root, "unowned-payload.txt")
        payload.writeText("must be preserved")
        try {
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("A canonical-looking final directory without its owner record is unowned", root.isDirectory)
            assertEquals("must be preserved", payload.readText())
        } finally {
            deleteTreeWithoutFollowingLinks(root.toPath())
        }
    }

    @Test
    fun orphanSweepPreservesStagingFixtureDirectoryWithoutOwnerRecord() {
        val runId = UUID.randomUUID().toString()
        val root = File(ensureFixtureRootContainer(), ".glafira-backup-test-staging-$runId")
        assertTrue(root.mkdir())
        val payload = File(root, "unowned-staging-payload.txt")
        payload.writeText("must be preserved")
        try {
            cleanupOwnedLeftoverRollbackFixture()
            assertTrue("A staging directory without its post-mkdir owner record is ambiguous", root.isDirectory)
            assertEquals("must be preserved", payload.readText())
        } finally {
            deleteTreeWithoutFollowingLinks(root.toPath())
        }
    }

    @Test
    fun sharedContainerReservationPreservesPreexistingStagingWithoutOwnerEvidence() {
        val parent = appContext.cacheDir
        val suffix = UUID.randomUUID().toString()
        val name = "glafira-backup-test-fixtures-unclaimed-$suffix"
        val reservationName = ".$name.reservation"
        val stagingName = ".$name.staging-$suffix"
        val reservation = File(parent, reservationName)
        val staging = File(parent, stagingName).apply { check(mkdir()) }
        val canary = File(staging, "unowned-canary.txt").apply { writeText("preserve-me") }
        val final = File(parent, name)
        reservation.writeText("GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1\n$stagingName")
        try {
            assertThrows(IllegalStateException::class.java) {
                ensureOwnedTestDirectory(
                    parent = parent,
                    directoryName = name,
                    ownerValue = "GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1",
                    reservationName = reservationName
                )
            }
            assertTrue(staging.isDirectory)
            assertEquals("preserve-me", canary.readText())
            assertTrue("Ambiguous reservation remains available for inspection", reservation.isFile)
            assertFalse(final.exists())
        } finally {
            if (staging.exists()) deleteTreeWithoutFollowingLinks(staging.toPath())
            if (reservation.exists()) reservation.delete()
            syncMarkerDirectory(parent)
        }
    }

    @Test
    fun interruptedSharedContainerCleanupResumesAfterOwnerMarkerRemoval() {
        val parent = appContext.cacheDir
        val suffix = UUID.randomUUID().toString()
        val name = "glafira-backup-test-fixtures-cleanup-$suffix"
        val reservationName = ".$name.reservation"
        val stagingName = ".$name.staging-$suffix"
        val reservation = File(parent, reservationName)
        val staging = File(parent, stagingName).apply { check(mkdir()) }
        val payload = File(staging, "partially-cleaned-payload.txt").apply { writeText("owned-cleanup") }
        val final = File(parent, name)
        reservation.writeText("GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1\n$stagingName\nCLEANUP")
        try {
            val recovered = ensureOwnedTestDirectory(
                parent = parent,
                directoryName = name,
                ownerValue = "GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1",
                reservationName = reservationName
            )
            assertTrue(recovered.isDirectory)
            assertTrue(File(recovered, "directory.owner").isFile)
            assertFalse("A CLEANUP reservation resumes deletion without the already-removed owner marker", staging.exists())
            assertFalse("The reservation is cleared after cleanup and republishing", reservation.exists())
        } finally {
            if (final.exists()) deleteTreeWithoutFollowingLinks(final.toPath())
            if (staging.exists()) deleteTreeWithoutFollowingLinks(staging.toPath())
            if (reservation.exists()) reservation.delete()
            syncMarkerDirectory(parent)
        }
    }

    @Test
    fun interruptedSharedContainerPublicationIsReclaimedFromDurableReservation() {
        val parent = appContext.cacheDir
        val suffix = UUID.randomUUID().toString()
        val name = "glafira-backup-test-fixtures-recovery-$suffix"
        val reservationName = ".$name.reservation"
        val stagingName = ".$name.staging-$suffix"
        val reservation = File(parent, reservationName)
        val staging = File(parent, stagingName)
        val final = File(parent, name)
        assertFalse(final.exists())
        assertFalse(reservation.exists())
        assertTrue(reservation.createNewFile())
        FileOutputStream(reservation, false).use { output ->
            output.write("GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1\n$stagingName".toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        syncMarkerDirectory(parent)
        assertTrue(staging.mkdir())
        File(staging, "directory.owner").writeText("GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1")
        File(staging, "partial-after-owner-marker").writeText("fixture-owned")
        try {
            val recovered = ensureOwnedTestDirectory(
                parent = parent,
                directoryName = name,
                ownerValue = "GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1",
                reservationName = reservationName
            )
            assertTrue(recovered.isDirectory)
            assertEquals("GLAFIRA_BACKUP_TEST_ROOT_CONTAINER_V1",
                File(recovered, "directory.owner").readText(Charsets.UTF_8))
            assertFalse("The interrupted staging directory is reclaimed", staging.exists())
            assertFalse("The durable reservation is cleared only after publication", reservation.exists())
        } finally {
            if (final.exists()) deleteTreeWithoutFollowingLinks(final.toPath())
            if (staging.exists()) deleteTreeWithoutFollowingLinks(staging.toPath())
            if (reservation.exists()) reservation.delete()
            syncMarkerDirectory(parent)
        }
    }

    @Test
    fun failedExclusiveMkdirNeverDeletesPreexistingFixtureLookingDirectory() {
        val runId = UUID.randomUUID().toString()
        val existing = File(ensureFixtureRootContainer(), "glafira-backup-test-" + runId)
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
        val ownerDirectory = ensureFixtureKeyOwnerDirectory()
        val directoryMarker = File(ownerDirectory, "glafira-test-key-owner-" + runId + "-primary")
        assertTrue(directoryMarker.mkdir())
        val temporaryDirectory = File(ownerDirectory, ".glafira-test-key-owner-" + runId + "-primary." + UUID.randomUUID() + ".tmp")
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
    fun orphanCleanupPreservesRollbackKeyWhenOwnerMarkerExistsWithoutPendingJournal() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val fixtureContainer = ensureFixtureRootContainer()
        val root = File(fixtureContainer, "glafira-backup-test-$runId")
        assertTrue(root.mkdir())
        val cipher = GlafiraRollbackSnapshotCipher(alias)
        var passed = false
        try {
            registerFixtureKeyAlias(alias, runId)
            writeFixtureRootOwnerMarker(runId, root, alias)
            val source = File(root, "source.db").apply { writeText("fixture rollback source") }
            val encrypted = File(root, "safety.db")
            cipher.encrypt(source, encrypted)
            val noBackup = File(root, "no-backup").apply { mkdirs() }
            val owner = File(noBackup, "glafira-backup-instrumentation-owner").apply {
                writeText(runId, Charsets.UTF_8)
            }

            assertFalse("The simulated failure occurred before restore.pending publication",
                File(noBackup, "glafira-restore-journal/restore.pending").exists())
            cleanupOwnedLeftoverRollbackFixture()

            assertTrue("The fixture root remains available for recovery", root.isDirectory)
            assertTrue("The rollback key remains available for recovery", cipher.keyExists())
            assertTrue("The operation owner marker remains available for recovery", owner.isFile)
            passed = true
        } finally {
            if (passed) {
                if (cipher.keyExists()) cipher.deleteKey()
                if (root.exists()) deleteTreeWithoutFollowingLinks(root.toPath())
                clearFixtureKeyAliasOwner(alias, runId)
                syncMarkerDirectory(fixtureContainer)
            }
        }
    }

    @Test
    fun orphanCleanupPreservesSymlinkRootsAndTheirTargets() {
        val runId = UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        val ownerDirectory = ensureFixtureKeyOwnerDirectory()
        val marker = File(ownerDirectory, "glafira-test-key-owner-" + runId + "-primary")
        FileOutputStream(marker).use { output ->
            output.write(alias.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        val fixtureContainer = ensureFixtureRootContainer()
        val target = File(appContext.cacheDir, "unrelated-target-" + runId).apply {
            mkdir()
            File(this, "keep.txt").writeText("must-survive")
        }
        val root = File(fixtureContainer, "glafira-backup-test-" + runId)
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
        val ownerDirectory = ensureFixtureKeyOwnerDirectory()
        val tempName = ".glafira-test-key-owner-" + validRun + "-primary." + UUID.randomUUID() + ".tmp"
        val validTemp = File(ownerDirectory, tempName).apply { writeText("partial-registration") }
        val unownedMatchingTemp = File(appContext.noBackupFilesDir, tempName).apply { writeText("must-survive-outside-owner-directory") }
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
            assertFalse("Canonical interrupted registration inside the verified owner directory is reclaimed", validTemp.exists())
            assertTrue("A matching file outside the verified owner directory is preserved", unownedMatchingTemp.exists())
            malformed.forEach { assertTrue("Malformed unrelated marker is preserved", it.exists()) }
        } finally {
            validTemp.delete()
            unownedMatchingTemp.delete()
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
                            val markerExists = Files.exists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)
                            if (markerExists) {
                                check(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                    !Files.isSymbolicLink(marker.toPath())
                                ) { "Refusing to follow a linked or non-regular rollback owner marker." }
                            }
                            if (markerExists && marker.readText(Charsets.UTF_8) == runId) {
                                val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
                                val journalOwner = File(journal, "test-owner")
                                val journalExists = Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
                                if (primaryFailure != null && (journalExists || rollbackKeyExists())) {
                                    throw IllegalStateException(
                                        "Preserving fixture root, journal and fixture key after a failed test."
                                    )
                                }
                                if (journalExists) {
                                    check(Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                        !Files.isSymbolicLink(journal.toPath())
                                    ) { "Refusing to traverse a linked or non-directory rollback journal." }
                                    check(Files.isRegularFile(journalOwner.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                        !Files.isSymbolicLink(journalOwner.toPath()) &&
                                        journalOwner.readText(Charsets.UTF_8) == runId
                                    ) {
                                        "Refusing to claim or delete a rollback journal without matching no-follow fixture ownership."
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
    fun rollbackOwnerMarkerPartialWriteFailureNeverPublishesMarker() {
        val runId = UUID.randomUUID().toString()
        val marker = rollbackOwnerMarker(runId)
        assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                runId,
                afterPartialWrite = { throw IOException("injected after partial write") }
            )
        }
        assertFalse(marker.exists())
        assertTrue(marker.parentFile?.listFiles { file -> file.name.startsWith(".${marker.name}.") }?.isEmpty() != false)
    }

    @Test
    fun rollbackOwnerMarkerDirectorySyncFailureRetainsCompletePublishedMarker() {
        val runId = UUID.randomUUID().toString()
        val marker = rollbackOwnerMarker(runId)
        assertThrows(IOException::class.java) {
            writeRollbackOwnerMarker(
                runId,
                beforeDirectorySync = { throw IOException("injected parent sync failure") }
            )
        }
        assertTrue(marker.isFile)
        assertEquals(runId, marker.readText(Charsets.UTF_8))
        clearRollbackOwnerMarker(runId)
    }

    @Test
    fun coordinatorArchiveContainsCoreDatabaseSnapshot() = runBlocking {
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-test-passphrase-2026".toCharArray()
        val archive = coordinator.create(passphrase)
        try {
            val verification = coordinator.verify(archive, passphrase)
            assertEquals("Archive creation must enter the pending-delivery pause exactly once", 1, fixtureRuntimeHooks.pauseCount)
            assertTrue("Portable snapshot export must occur inside the active pause", fixtureRuntimeHooks.snapshotExportObservedWhilePaused)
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
            assertEquals("Successful restore must invoke the pause hook exactly once", 1, fixtureRuntimeHooks.pauseContexts.size)
            assertTrue("Successful restore must pass the fixture context by identity",
                fixtureRuntimeHooks.pauseContexts.single() === context)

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
            withOwnedRestoreJournal {
                // Publish the synthetic journal only after the active-work guard succeeds;
                // an intentional skip must not leave an unowned sentinel behind.
                val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
                check(journal.mkdirs())
                val sentinel = File(journal, "must-survive-pre-rollback-validation")
                sentinel.writeText("pre-rollback-sentinel", Charsets.UTF_8)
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
            // Preserve the journal, key and both ownership markers on any failed
            // plaintext assertion so the leak remains inspectable after teardown.
            if (ownsFixture && primaryFailure == null) try {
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
        store.enqueue(task("post-snapshot-task"))
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            withOwnedRollbackKey {
                // Fail both the initial cleanup and its immediate recovery retry. The
                // durable commit is already published, so restore must report success
                // while preserving the journal for a later cleanup pass.
                fixtureRuntimeHooks.failCommittedCleanupCount = 2
                val pending = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertTrue("Committed restore returns its verified result while cleanup remains pending",
                    pending.verification.fileCount > 0)
                assertTrue("Committed journal remains available for later cleanup", File(journal, "restore.committed").isFile)
                assertTrue("Rollback evidence remains while cleanup is pending", File(journal, "database.db").isFile)
                assertNull("A post-snapshot task must be absent after committed restore",
                    store.getTask("post-snapshot-task"))
                assertEquals("Both cleanup attempts must have been exercised",
                    0, fixtureRuntimeHooks.failCommittedCleanupCount)
                fixtureRuntimeHooks.failCommittedCleanupCount = 0
                isolatedCoordinator().recover(passphrase)
                assertFalse("A later recovery pass removes the committed journal", journal.exists())
                assertTrue("The selected archive's task remains restored", store.getTask("restore-cleanup-pending") != null)
                assertNull("Recovery must not roll the queue back to the pre-restore state",
                    store.getTask("post-snapshot-task"))
            }
        } finally {
            fixtureRuntimeHooks.failCommittedCleanupCount = 0
            archive.delete()
            passphrase.fill(0.toChar())
        }
    }

    @Test
    fun restoreReportsSuccessWhenCommitIsReconfirmedBeforeCleanupFails() = runBlocking {
        store.enqueue(task("committed-after-resync"))
        val coordinator = isolatedCoordinator()
        val passphrase = "GLAFIRA-commit-resync-retry".toCharArray()
        val archive = coordinator.create(passphrase)
        store.enqueue(task("must-disappear-after-restore"))
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        try {
            withOwnedRollbackKey {
                fixtureRuntimeHooks.failCommittedMarkerDirectorySyncOnce = true
                fixtureRuntimeHooks.failCommittedCleanupOnce = true
                val pending = assertThrows(CommittedRestoreCleanupPendingException::class.java) {
                    runBlocking { coordinator.restore(archive, passphrase) }
                }
                assertFalse("The post-rename failure hook must be consumed by the retry test", fixtureRuntimeHooks.failCommittedMarkerDirectorySyncOnce)
                val verification = pending.verification
                assertTrue("A durably reconfirmed restore returns its verification result with cleanup pending",
                    verification.fileCount > 0)
                assertTrue("The committed journal remains for a later cleanup retry",
                    File(journal, "restore.committed").isFile)
                assertTrue("Rollback evidence remains until cleanup is retried",
                    File(journal, "database.db").isFile)
                assertNotNull("The selected archive state is committed",
                    store.getTask("committed-after-resync"))
                assertNull("Pre-restore work is not resurrected after commit confirmation",
                    store.getTask("must-disappear-after-restore"))
                fixtureRuntimeHooks.failCommittedMarkerDirectorySyncOnce = false
                fixtureRuntimeHooks.failCommittedCleanupOnce = false
                isolatedCoordinator().recover(passphrase)
                assertFalse("A later recovery pass clears the committed journal", journal.exists())
                assertNotNull(store.getTask("committed-after-resync"))
                assertNull(store.getTask("must-disappear-after-restore"))
            }
        } finally {
            fixtureRuntimeHooks.failCommittedMarkerDirectorySyncOnce = false
            fixtureRuntimeHooks.failCommittedCleanupOnce = false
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
            val readerCipher = GlafiraRollbackSnapshotCipher(
                "glafira_test_rollback_" + runId.replace("-", "") + "_second"
            )
            val readerKeyCanary = File(context.cacheDir, "v3-reader-key-canary-$runId")
            val readerKeyCiphertext = File(context.cacheDir, "v3-reader-key-canary-$runId.enc")
            val passphrase = "GLAFIRA-${UUID.randomUUID()}-${UUID.randomUUID()}".toCharArray()
            var expectedTask: GlafiraTask? = null
            var ownsFixture = false
            var ownsReaderAlias = false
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
                        registerFixtureKeyAlias(readerCipher.keyAlias, runId)
                        ownsReaderAlias = true
                        readerKeyCanary.writeText("reader-key-must-survive-writer-recovery")
                        readerCipher.encrypt(readerKeyCanary, readerKeyCiphertext)
                        assertTrue("Independent reader key must exist before recovery", readerCipher.keyExists())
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
                withTimeout(MAINTENANCE_TIMEOUT_MILLIS) {
                    GlafiraCoreBackupCoordinator(context, store, readerCipher, fixtureRuntimeHooks)
                        .recover(passphrase)
                }
                assertEquals(expectedTask, store.getTask("known-good-before-marker"))
                assertNull(store.getTask("mutated-after-marker"))
                assertEquals("known-good-before-marker", knownGood.readText(Charsets.UTF_8))
                assertFalse("Files created after the marker must be removed", createdAfterMarker.exists())
                assertFalse("Successful recovery must clear the pending marker", marker.exists())
                assertFalse("Successful recovery must remove the rollback journal", journal.exists())
                assertFalse("Recovery must delete the writer's journal key", rollbackKeyExists())
                assertTrue("Recovery must preserve the fresh coordinator's independent reader key", readerCipher.keyExists())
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
                readerKeyCanary.delete()
                readerKeyCiphertext.delete()
                if (ownsReaderAlias) {
                    if (readerCipher.keyExists()) readerCipher.deleteKey()
                    clearFixtureKeyAliasOwner(readerCipher.keyAlias, runId)
                }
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
    fun recoveryRejectsJournalRootSymlinkAndDanglingCommittedMarker() = runBlocking {
            val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
            val target = File(context.cacheDir, "recovery-journal-symlink-target-$testRunId").apply {
                check(mkdir())
            }
            val canary = File(target, "canary.txt").apply { writeText("preserve-recovery-target") }
            val missingTarget = File(context.cacheDir, "missing-committed-marker-target-$testRunId")
            val passphrase = "recovery-symlink-test".toCharArray()
            try {
                Files.createSymbolicLink(journal.toPath(), target.toPath())
                assertTrue("A linked journal root is interrupted recovery state",
                    GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
                val rootFailure = runCatching { isolatedCoordinator().recover(passphrase) }.exceptionOrNull()
                assertTrue("Recovery must reject a linked journal root before traversal: $rootFailure",
                    rootFailure is IOException)
                assertTrue("The journal root symlink is preserved", Files.isSymbolicLink(journal.toPath()))
                assertEquals("The linked target remains untouched", "preserve-recovery-target", canary.readText())

                Files.delete(journal.toPath())
                check(journal.mkdir())
                val committedMarker = File(journal, "restore.committed")
                Files.createSymbolicLink(committedMarker.toPath(), missingTarget.toPath())
                assertTrue("A dangling committed marker is present without following its target",
                    GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
                val markerFailure = runCatching { isolatedCoordinator().recover(passphrase) }.exceptionOrNull()
                assertTrue("Recovery must reject a dangling committed marker: $markerFailure",
                    markerFailure is IOException)
                assertTrue("The dangling marker remains for diagnosis", Files.isSymbolicLink(committedMarker.toPath()))
                assertFalse("Rejected recovery must not create a rollback key", rollbackKeyExists())
            } finally {
                passphrase.fill('\u0000')
                if (Files.isSymbolicLink(journal.toPath())) Files.delete(journal.toPath())
                if (Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    BackupFixtureDirectoryOwnership.deleteTreeWithoutFollowingLinks(journal.toPath())
                }
                check(target.deleteRecursively())
            }
    }

    @Test
    fun ownedRollbackCleanupRejectsJournalSymlinkWithoutTouchingTarget() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val target = File(context.cacheDir, "rollback-journal-symlink-target-$testRunId").apply {
            check(mkdir())
        }
        val canary = File(target, "canary.txt").apply { writeText("preserve-outside-journal") }
        assertFalse("The fixture journal must start absent", journal.exists())
        try {
            val failure = runCatching {
                withOwnedRollbackKey {
                    Files.createSymbolicLink(journal.toPath(), target.toPath())
                }
            }.exceptionOrNull()
            assertTrue("Cleanup must reject a linked journal before traversing it: $failure",
                failure is IllegalStateException)
            assertTrue("The journal symlink itself must be preserved for diagnosis",
                Files.isSymbolicLink(journal.toPath()))
            assertEquals("Files outside the journal must remain untouched",
                "preserve-outside-journal", canary.readText())
            assertFalse("No writer key should be created by the rejected cleanup fixture", rollbackKeyExists())
        } finally {
            if (Files.isSymbolicLink(journal.toPath())) Files.delete(journal.toPath())
            clearRollbackOwnerMarker(testRunId)
            check(target.deleteRecursively())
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
    fun committedJournalCleanupCanBeReenteredWithoutRollbackKey() = runBlocking {
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal").apply { check(mkdirs()) }
        val pending = File(journal, "restore.pending").apply { writeText("GLAFIRA_RESTORE_ROLLBACK_V3") }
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
            // Keep any remaining journal evidence for teardown and the next setup sweep.
        }
    }

    companion object {
        private const val MAINTENANCE_TIMEOUT_MILLIS = 10_000L
    }
}
