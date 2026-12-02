package com.micronizationlab.glafira

import android.content.Context
import android.content.SharedPreferences
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import android.system.Os
import android.system.OsConstants
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlafiraPortableSnapshotInstrumentedTest {
    private val appContext: Context = ApplicationProvider.getApplicationContext()
    private lateinit var context: Context
    private lateinit var testRoot: File
    private var ownsTestRoot = false
    private var fixtureLifetimeLease: AutoCloseable? = null
    private lateinit var rollbackAliasOwnerMarker: File
    private var ownsRollbackAliasOwnerMarker = false
    private lateinit var store: GlafiraTaskStore
    private lateinit var snapshot: File
    private lateinit var rollbackCipher: GlafiraRollbackSnapshotCipher
    private val journal get() = File(context.noBackupFilesDir, "glafira-restore-journal")

    private class IsolatedSnapshotContext(base: Context, root: File) : ContextWrapper(base) {
        private val databases = File(root, "databases").apply { mkdirs() }
        private val files = File(root, "files").apply { mkdirs() }
        private val noBackup = File(root, "no-backup").apply { mkdirs() }
        private val cache = File(root, "cache").apply { mkdirs() }
        private val sharedPreferencesDirectory = File(root, "shared_prefs")
        private val sharedPreferences = linkedMapOf<String, FixtureSharedPreferences>()
        fun fixturePreferenceFile(name: String): File =
            fixturePreferenceFile(sharedPreferencesDirectory, name)

        override fun deleteSharedPreferences(name: String): Boolean {
            val file = fixturePreferenceFile(name)
            val path = file.toPath()
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) {
                    "Refusing to delete a non-file or linked fixture preference snapshot."
                }
                check(Files.deleteIfExists(path)) { "Could not delete fixture preference snapshot." }
                syncFixtureDirectory(checkNotNull(file.parentFile))
            }
            synchronized(sharedPreferences) { sharedPreferences.remove(name) }
            return true
        }
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(databases, name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            SQLiteDatabase.openDatabase(getDatabasePath(name).absolutePath, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun deleteDatabase(name: String): Boolean = getDatabasePath(name).delete()
        override fun databaseList(): Array<String> = databases.list() ?: emptyArray()
        override fun getFilesDir(): File = files
        override fun getNoBackupFilesDir(): File = noBackup
        override fun getCacheDir(): File = cache
        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
            synchronized(sharedPreferences) {
                sharedPreferences.getOrPut(name) { FixtureSharedPreferences(fixturePreferenceFile(name)) }
            }
    }

    private var fixturePauseCalls = 0
    private var fixtureRestorePauseCalls = 0
    private val fixtureHooks = object : GlafiraBackupRuntimeHooks {
        override suspend fun <T> withPaused(block: () -> T): T {
            fixturePauseCalls++
            return block()
        }
        override fun pauseForRestore(context: Context) {
            fixtureRestorePauseCalls++
        }
        override fun safePreferencesFile(context: Context): File =
            (context as IsolatedSnapshotContext).fixturePreferenceFile("glafira_prefs")
        override fun beforeCommittedJournalCleanup() = Unit
    }

    private fun coordinator() = GlafiraCoreBackupCoordinator(context, store, rollbackCipher, fixtureHooks)

    private fun ensurePortableKeyOwnerDirectory(
        runId: String,
        parent: File = appContext.noBackupFilesDir,
        directoryName: String = "glafira-backup-test-key-owners"
    ): File = BackupFixtureDirectoryOwnership.ensureOwnedTestDirectory(
        parent,
        directoryName,
        "GLAFIRA_BACKUP_TEST_KEY_OWNERS_V1",
        ".$directoryName.reservation",
        runId
    )

    @Before fun prepare() {
        fixtureLifetimeLease = BackupFixtureLifetimeLock.acquire(appContext.noBackupFilesDir)
        val runId = java.util.UUID.randomUUID().toString()
        val alias = "glafira_test_rollback_" + runId.replace("-", "")
        testRoot = File(appContext.cacheDir, "glafira-portable-snapshot-$runId")
        check(testRoot.mkdir()) { "Could not create isolated portable snapshot fixture." }
        ownsTestRoot = true
        val rootOwner = File(testRoot, "fixture.owner")
        check(rootOwner.createNewFile()) { "Portable fixture root owner already exists." }
        FileOutputStream(rootOwner, false).use { output ->
            output.write("$runId\n$alias".toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        syncFixtureDirectory(testRoot)
        context = IsolatedSnapshotContext(appContext, testRoot)

        // Publish the shared owner directory through a durable reservation and staging
        // directory before registering this run's alias or creating its Keystore key.
        val ownerDirectory = ensurePortableKeyOwnerDirectory(runId)
        rollbackAliasOwnerMarker = File(ownerDirectory, "glafira-test-key-owner-$runId-primary")
        val markerTemporary = File(
            ownerDirectory,
            ".glafira-test-key-owner-$runId-primary.${java.util.UUID.randomUUID()}.tmp"
        )
        check(markerTemporary.createNewFile()) { "Could not create portable alias-owner marker temp." }
        try {
            FileOutputStream(markerTemporary, false).use { output ->
                output.write("PORTABLE\n$alias".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            check(markerTemporary.renameTo(rollbackAliasOwnerMarker)) {
                "Could not atomically publish portable alias-owner marker."
            }
            ownsRollbackAliasOwnerMarker = true
            syncFixtureDirectory(ownerDirectory)
        } finally {
            if (markerTemporary.exists()) check(markerTemporary.delete()) {
                "Could not remove incomplete portable alias-owner marker temp."
            }
        }
        rollbackCipher = GlafiraRollbackSnapshotCipher(alias)
        store = GlafiraTaskStore(context)
        snapshot = File(context.cacheDir, "portable-test.json")
    }
    @After fun clean() {
        try {
            if (::store.isInitialized) store.close()
            val recoveryPending = ::context.isInitialized &&
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)
            if (!recoveryPending) {
                if (::rollbackCipher.isInitialized) rollbackCipher.deleteKey()
                // Keep the durable alias-owner record until the owned fixture root is gone.
                // If recovery is pending or its state cannot be inspected, preserve the key,
                // journal, root and owner marker for the shared orphan sweep/owner review.
                if (ownsTestRoot && ::testRoot.isInitialized &&
                    Files.exists(testRoot.toPath(), LinkOption.NOFOLLOW_LINKS)
                ) {
                    BackupFixtureDirectoryOwnership.deleteTreeWithoutFollowingLinks(testRoot.toPath())
                    ownsTestRoot = false
                }
                if (ownsRollbackAliasOwnerMarker && ::rollbackAliasOwnerMarker.isInitialized &&
                    rollbackAliasOwnerMarker.exists()
                ) {
                    check(rollbackAliasOwnerMarker.delete())
                    ownsRollbackAliasOwnerMarker = false
                    syncFixtureDirectory(checkNotNull(rollbackAliasOwnerMarker.parentFile))
                }
            }
        } finally {
            try {
                fixtureLifetimeLease?.close()
            } finally {
                fixtureLifetimeLease = null
            }
        }
    }

    private fun syncFixtureDirectory(directory: File) {
        val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY or OsConstants.O_DIRECTORY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }
    private fun task(id: String) = GlafiraTask(taskId = id, projectId = "portable-project",
        taskType = "project.read", payload = "payload-$id", origin = "owner",
        createdAtMillis = 1000, updatedAtMillis = 1000, idempotencyKey = "portable-$id")

    @Test fun interruptedPortableOwnerDirectoryReservationReclaimsOnlyItsStagingPath() {
        val runId = java.util.UUID.randomUUID().toString()
        val parent = File(appContext.cacheDir, "portable-owner-reservation-$runId").apply {
            check(mkdir())
        }
        val directoryName = "glafira-backup-test-key-owners"
        val ownerValue = "GLAFIRA_BACKUP_TEST_KEY_OWNERS_V1"
        val reservation = File(parent, ".$directoryName.reservation")
        val stagingName = ".$directoryName.staging-$runId"
        val staging = File(parent, stagingName)
        val sibling = File(parent, "unrelated-sibling").apply { writeText("preserve-me") }
        assertTrue(staging.mkdir())
        File(staging, "directory.owner").writeText(ownerValue)
        File(staging, "partial-owner.tmp").writeText("incomplete")
        reservation.writeText("$ownerValue\n$stagingName")
        try {
            val resolved = ensurePortableKeyOwnerDirectory(runId, parent, directoryName)
            assertTrue(resolved.isDirectory)
            assertTrue(File(resolved, "directory.owner").isFile)
            assertFalse("The reservation's exact interrupted staging path is reclaimed", staging.exists())
            assertTrue("An unrelated sibling must survive staging recovery", sibling.readText() == "preserve-me")
            assertFalse("The completed reservation is removed after recovery", reservation.exists())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test fun portableOwnerReservationPreservesStagingWithoutPostMkdirOwnership() {
        val runId = java.util.UUID.randomUUID().toString()
        val parent = File(appContext.cacheDir, "portable-owner-unclaimed-$runId").apply { check(mkdir()) }
        val directoryName = "glafira-backup-test-key-owners"
        val ownerValue = "GLAFIRA_BACKUP_TEST_KEY_OWNERS_V1"
        val stagingName = ".$directoryName.staging-$runId"
        val staging = File(parent, stagingName).apply { check(mkdir()) }
        val canary = File(staging, "unowned-canary.txt").apply { writeText("preserve-me") }
        val reservation = File(parent, ".$directoryName.reservation").apply {
            writeText("$ownerValue\n$stagingName")
        }
        try {
            assertThrows(IllegalStateException::class.java) {
                ensurePortableKeyOwnerDirectory(runId, parent, directoryName)
            }
            assertTrue(staging.isDirectory)
            assertEquals("preserve-me", canary.readText())
            assertTrue("Ambiguous reservation is retained for safe manual recovery", reservation.isFile)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test fun publishedPortableOwnerDirectoryWithUnexpectedStagingIsPreservedForInspection() {
        val runId = java.util.UUID.randomUUID().toString()
        val parent = File(appContext.cacheDir, "portable-owner-published-$runId").apply {
            check(mkdir())
        }
        val directoryName = "glafira-backup-test-key-owners"
        val ownerValue = "GLAFIRA_BACKUP_TEST_KEY_OWNERS_V1"
        val directory = File(parent, directoryName).apply { check(mkdir()) }
        File(directory, "directory.owner").writeText(ownerValue)
        val stagingName = ".$directoryName.staging-$runId"
        val staging = File(parent, stagingName).apply { check(mkdir()) }
        File(staging, "directory.owner").writeText(ownerValue)
        val reservation = File(parent, ".$directoryName.reservation").apply {
            writeText("$ownerValue\n$stagingName")
        }
        val sibling = File(parent, "unrelated-sibling").apply { writeText("preserve-me") }
        try {
            assertThrows(IllegalStateException::class.java) {
                ensurePortableKeyOwnerDirectory(runId, parent, directoryName)
            }
            assertTrue("Ambiguous final and staging directories are both preserved", directory.isDirectory && staging.isDirectory)
            assertTrue("Reservation remains for explicit recovery", reservation.isFile)
            assertEquals("Unrelated sibling remains untouched", "preserve-me", sibling.readText())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test fun portableSnapshotPreferencesNeverTouchInstalledApplicationSettings() {
        val installed = appContext.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val before = installed.all.toMap()
        val canary = "fixture-only-${java.util.UUID.randomUUID()}"
        val fixturePreferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        assertTrue(fixturePreferences.edit().putString(canary, "isolated").commit())

        val fixturePath = (context as IsolatedSnapshotContext).fixturePreferenceFile("glafira_prefs")
        assertTrue("Fixture preferences must be stored under the isolated root",
            fixturePath.canonicalPath.startsWith(testRoot.canonicalPath + File.separator))
        assertTrue("Fixture preference backing file must exist", fixturePath.isFile)
        assertFalse("The installed application's preferences must not receive fixture keys",
            installed.contains(canary))
        assertEquals("Installed preferences must remain byte-for-byte logically unchanged",
            before, installed.all)
    }

    @Test fun fixturePreferenceEditorDoesNotReplayCommittedChanges() {
        val preferences = context.getSharedPreferences("editor-reuse", Context.MODE_PRIVATE)
        val editor = preferences.edit().clear().putString("first", "one")
        assertTrue(editor.commit())
        assertTrue(preferences.edit().putString("intervening", "keep").commit())
        assertTrue(editor.putString("second", "two").commit())

        assertEquals("one", preferences.getString("first", null))
        assertEquals("two", preferences.getString("second", null))
        assertEquals("keep", preferences.getString("intervening", null))
    }

    @Test fun fixturePreferencesReloadExistingSnapshotWithoutDroppingUntouchedValues() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("reopen")
        val first = FixtureSharedPreferences(file)
        assertTrue(first.edit().putString("kept", "value").putInt("count", 7).commit())

        val reopened = FixtureSharedPreferences(file)
        assertEquals("value", reopened.getString("kept", null))
        assertEquals(7, reopened.getInt("count", -1))
        assertTrue(reopened.edit().putBoolean("new", true).commit())
        assertEquals("value", reopened.getString("kept", null))
        assertEquals(7, reopened.getInt("count", -1))
    }

    @Test fun fixturePreferenceNamesRejectTraversalAndAliasedPaths() {
        val isolated = context as IsolatedSnapshotContext
        assertThrows(IllegalArgumentException::class.java) { isolated.fixturePreferenceFile("../escape") }
        assertThrows(IllegalArgumentException::class.java) { isolated.fixturePreferenceFile("./probe") }
        assertThrows(IllegalArgumentException::class.java) { isolated.fixturePreferenceFile("sub/../probe") }
        assertNotEquals(
            isolated.fixturePreferenceFile("probe").canonicalPath,
            isolated.fixturePreferenceFile("probe.xml").canonicalPath
        )
        val parent = File(testRoot, "preference-path-ancestors").apply { check(mkdir()) }
        val target = File(parent, "outside-preferences").apply { check(mkdir()) }
        val linkedRoot = File(parent, "linked-shared-prefs")
        try {
            Files.createSymbolicLink(linkedRoot.toPath(), target.toPath())
            assertThrows(IllegalStateException::class.java) {
                fixturePreferenceFile(linkedRoot, "safe-name")
            }
            val linkedAncestor = File(parent, "linked-ancestor")
            Files.createSymbolicLink(linkedAncestor.toPath(), target.toPath())
            assertThrows(IllegalStateException::class.java) {
                fixturePreferenceFile(File(linkedAncestor, "nested-shared-prefs"), "safe-name")
            }
            assertTrue(Files.isSymbolicLink(linkedRoot.toPath()))
            assertTrue(Files.isSymbolicLink(linkedAncestor.toPath()))
        } finally {
            if (Files.isSymbolicLink(linkedRoot.toPath())) Files.delete(linkedRoot.toPath())
            val linkedAncestor = File(parent, "linked-ancestor")
            if (Files.isSymbolicLink(linkedAncestor.toPath())) Files.delete(linkedAncestor.toPath())
            check(target.deleteRecursively())
            check(parent.deleteRecursively())
        }
    }

    @Test fun deleteSharedPreferencesRemovesOnlyFixtureStorageAndEvictsItsCache() {
        val installed = appContext.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val before = installed.all.toMap()
        val canary = "fixture-delete-${java.util.UUID.randomUUID()}"
        val fixture = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        assertTrue(fixture.edit().putString(canary, "isolated").commit())
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("glafira_prefs")
        assertTrue(file.isFile)

        assertTrue(context.deleteSharedPreferences("glafira_prefs"))
        assertFalse("Fixture preference file must be deleted", file.exists())
        assertFalse("A new fixture context lookup must not reuse the deleted cached snapshot",
            context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE).contains(canary))
        assertEquals("Installed application preferences must remain unchanged", before, installed.all)
    }

    @Test fun fixturePreferenceCommitRejectsOversizedSnapshotsWithoutReplacingLastGoodFile() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("limits")
        val preferences = FixtureSharedPreferences(file)
        assertTrue(preferences.edit().putString("baseline", "preserve").commit())

        val tooManyKeys = preferences.edit().clear()
        repeat(10_001) { index -> tooManyKeys.putString("key-$index", "value") }
        assertFalse("Writer must reject more keys than the reader can reopen", tooManyKeys.commit())
        assertEquals("Last good snapshot survives oversized key rejection",
            "preserve", FixtureSharedPreferences(file).getString("baseline", null))

        val oversizedSet = (0..10_000).map { "member-$it" }.toMutableSet()
        assertFalse("Writer must reject string sets larger than the reader limit",
            preferences.edit().putStringSet("oversized", oversizedSet).commit())
        val reopened = FixtureSharedPreferences(file)
        assertEquals("Last good snapshot survives oversized set rejection",
            "preserve", reopened.getString("baseline", null))
        assertFalse(reopened.contains("oversized"))
    }

    @Test fun portableFixtureCleanupRejectsRootSymlinkWithoutTouchingTarget() {
        val runId = java.util.UUID.randomUUID().toString()
        val parent = File(appContext.cacheDir, "portable-cleanup-symlink-$runId").apply { check(mkdir()) }
        val root = File(parent, "owned-root")
        val target = File(parent, "outside-target").apply { check(mkdir()) }
        val canary = File(target, "canary.txt").apply { writeText("preserve-outside-root") }
        try {
            Files.createSymbolicLink(root.toPath(), target.toPath())
            assertThrows(IllegalStateException::class.java) {
                BackupFixtureDirectoryOwnership.deleteTreeWithoutFollowingLinks(root.toPath())
            }
            assertTrue("The replaced fixture root symlink is preserved", Files.isSymbolicLink(root.toPath()))
            assertEquals("No target file may be deleted", "preserve-outside-root", canary.readText())
        } finally {
            if (Files.isSymbolicLink(root.toPath())) Files.delete(root.toPath())
            check(target.deleteRecursively())
            check(parent.deleteRecursively())
        }
    }

    @Test fun fixturePreferenceListenersRunOutsideTheStorageLock() {
        val preferences = context.getSharedPreferences("listener-lock", Context.MODE_PRIVATE)
        val readerFinished = CountDownLatch(1)
        val callbackRecorded = CountDownLatch(1)
        val readerFinishedDuringCallback = AtomicBoolean(false)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            val reader = Thread {
                changed.getString(key, null)
                readerFinished.countDown()
            }
            reader.start()
            readerFinishedDuringCallback.set(readerFinished.await(1, TimeUnit.SECONDS))
            callbackRecorded.countDown()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        try {
            assertTrue(preferences.edit().putString("probe", "value").commit())
            assertTrue("The listener callback must finish within the bounded wait",
                callbackRecorded.await(2, TimeUnit.SECONDS))
            assertTrue("A listener must not hold the storage lock while waiting on another reader",
                readerFinishedDuringCallback.get())
            assertTrue("The listener's reader must complete", readerFinished.await(1, TimeUnit.SECONDS))
        } finally {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    @Test fun importedPayloadAndResultAreReencryptedWithRecipientKey() {
        store.enqueue(task("completed"))
        store.claimNext(nowMillis = 2000)
        assertTrue(store.persistCoreTaskResult("completed", setOf(GlafiraTaskState.RUNNING), "actual-output", 3000))
        val source = GlafiraPortableCoreSnapshot(store)
        source.exportTo(snapshot)
        val parsed = source.readVerified(snapshot)
        val recipientKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        fun crypt(input: String, aad: String, writing: Boolean): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            if (writing) {
                cipher.init(Cipher.ENCRYPT_MODE, recipientKey)
                cipher.updateAAD(aad.toByteArray())
                return Base64.encodeToString(cipher.iv + cipher.doFinal(input.toByteArray()), Base64.NO_WRAP)
            }
            val bytes = Base64.decode(input, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, recipientKey, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(aad.toByteArray())
            return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)))
        }
        GlafiraPortableCoreSnapshot(store, encrypt = { text, aad -> crypt(text, aad, true) }).restore(parsed)
        val payload = store.readableDatabase.rawQuery("SELECT payload_ciphertext FROM core_tasks WHERE task_id='completed'", null)
            .use { assertTrue(it.moveToFirst()); it.getString(0) }
        val result = store.readableDatabase.rawQuery("SELECT result_ciphertext FROM core_task_results WHERE task_id='completed'", null)
            .use { assertTrue(it.moveToFirst()); it.getString(0) }
        assertEquals("payload-completed", crypt(payload, "completed|portable-project", false))
        assertEquals("actual-output", crypt(result, "completed|core-result|portable-project", false))
        assertThrows(Exception::class.java) { GlafiraTaskPayloadCrypto.decrypt(payload, "completed|portable-project") }
    }

    @Test fun taskPlanAndDependenciesSurviveWithoutExecutionAuthority() {
        store.enqueuePlan(GlafiraCoreTaskPlan("portable-plan-1", "portable-project", "plan-key-1", listOf(
            GlafiraCoreTaskPlanNode(task("parent")),
            GlafiraCoreTaskPlanNode(task("child"), setOf("parent"))
        ), 1000))
        val portable = GlafiraPortableCoreSnapshot(store)
        portable.exportTo(snapshot)
        portable.restore(portable.readVerified(snapshot))
        val plan = requireNotNull(store.taskPlan("portable-plan-1", "portable-project"))
        assertEquals(2, plan.nodes.size)
        assertEquals(GlafiraTaskState.WAITING_FOR_OWNER, store.getTask("parent")?.state)
        assertEquals(GlafiraTaskState.WAITING_FOR_OWNER, store.getTask("child")?.state)
        assertFalse(snapshot.readText().contains("core_desktop_leases"))
    }

    @Test fun interruptedRestoreRequiresCorrectPasswordAndRecoversLocalRollback() = runBlocking {
        store.enqueue(task("preserved"))
        check(journal.mkdirs())
        store.exportConsistentSnapshot(File(journal, "database.db"))
        val passphrase = "portable-recovery-passphrase".toCharArray()
        val safety = BackupArchive.create(context, passphrase)
        safety.copyTo(File(journal, "files.glb")); safety.delete()
        File(journal, "restore.pending").writeText("GLAFIRA_RESTORE_ROLLBACK_V2")
        store.writableDatabase.delete("core_tasks", null, null)
        val coordinator = coordinator()
        assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        assertThrows(Exception::class.java) { runBlocking { coordinator.recover("wrong-password-123".toCharArray()) } }
        assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        coordinator.recover(passphrase)
        assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        assertNotNull(store.getTask("preserved"))
        assertTrue("Recovery must use fixture-local delivery hooks", fixturePauseCalls > 0)
        assertTrue("Recovery must use fixture-local restore hooks", fixtureRestorePauseCalls > 0)
        passphrase.fill('\u0000')
    }

    @Test fun coordinatorEncryptsLocalRollbackDatabaseAndRecoversIt() = runBlocking {
        store.enqueue(task("preserved-encrypted"))
        val passphrase = "encrypted-local-rollback-passphrase".toCharArray()
        val coordinator = coordinator()
        coordinator.prepareRollback(passphrase)

        val encrypted = File(journal, "database.db")
        assertTrue(encrypted.isFile)
        assertEquals("GLAFIRA_RESTORE_ROLLBACK_V3", File(journal, "restore.pending").readText())
        assertFalse(encrypted.readBytes().take(15).toByteArray()
            .contentEquals("SQLite format 3".toByteArray(Charsets.US_ASCII)))

        val raw = File(context.cacheDir, "glafira-rollback-test-${java.util.UUID.randomUUID()}.tmp")
        try {
            rollbackCipher.decrypt(encrypted, raw)
            assertTrue(raw.readBytes().copyOfRange(0, 15).toString(Charsets.US_ASCII).startsWith("SQLite format 3"))
            store.writableDatabase.delete("core_tasks", null, null)
            assertNull(store.getTask("preserved-encrypted"))

            val staleRecovery = File(context.cacheDir, "glafira-rollback-recovery-stale.tmp")
            staleRecovery.writeText("SQLite format 3")
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            coordinator.recover(passphrase)
            assertFalse(staleRecovery.exists())
            assertNotNull(store.getTask("preserved-encrypted"))
            assertFalse(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            raw.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test fun missingRollbackKeyKeepsCoreBlockedAndDoesNotRegenerateKey() = runBlocking {
        store.enqueue(task("preserved-missing-key"))
        val passphrase = "encrypted-local-rollback-passphrase".toCharArray()
        val coordinator = coordinator()
        coordinator.prepareRollback(passphrase)
        store.writableDatabase.delete("core_tasks", null, null)
        assertNull(store.getTask("preserved-missing-key"))

        rollbackCipher.deleteKey()
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(keyStore.containsAlias(rollbackCipher.keyAlias))

        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { coordinator.recover(passphrase) }
        }
        assertTrue(error.message.orEmpty().contains("Core остаётся заблокирован"))
        assertEquals("ROLLBACK_KEY_MISSING", error.cause?.message)
        assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        val afterFailure = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(afterFailure.containsAlias(rollbackCipher.keyAlias))
        assertNull(store.getTask("preserved-missing-key"))
        passphrase.fill('\u0000')
    }

    @Test fun tamperedRollbackDatabaseIsRejectedBeforeSafetyArchiveChangesLiveFiles() = runBlocking {
        val guard = File(context.filesDir, "rollback-order-guard.txt").apply { writeText("before") }
        store.enqueue(task("preserved-tampered"))
        val passphrase = "encrypted-local-rollback-passphrase".toCharArray()
        val coordinator = coordinator()
        try {
            coordinator.prepareRollback(passphrase)
            guard.writeText("after")
            val encrypted = File(journal, "database.db")
            val bytes = encrypted.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
            encrypted.writeBytes(bytes)
            store.writableDatabase.delete("core_tasks", null, null)

            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking { coordinator.recover(passphrase) }
            }
            assertTrue(error.message.orEmpty().contains("Core остаётся заблокирован"))
            assertEquals("after", guard.readText())
            assertTrue(GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            assertNull(store.getTask("preserved-tampered"))
        } finally {
            guard.delete()
            passphrase.fill('\u0000')
        }
    }

    @Test fun hasInterruptedRestoreReportsOrphanedDecryptedRollbackTemporaryUntilRecovery() {
        val stale = File(context.cacheDir, "glafira-rollback-recovery-orphan.tmp")
        val passphrase = "GLAFIRA-portable-recovery-fixture".toCharArray()
        stale.writeText("sensitive plaintext")
        try {
            assertTrue("The orphaned plaintext rollback temp must keep Core blocked",
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
            runBlocking { coordinator().recover(passphrase) }
            assertFalse("Explicit recovery removes the orphaned decrypted rollback temp", stale.exists())
            assertFalse("Core is unblocked only after recovery cleanup", 
                GlafiraCoreBackupCoordinator.hasInterruptedRestore(context))
        } finally {
            passphrase.fill('\u0000')
            if (stale.exists()) check(stale.delete())
        }
    }

    @Test fun failedFixturePreferenceCommitDoesNotPublishUnpersistedValues() {
        val blockedParent = File(context.cacheDir, "fixture-preferences-parent-file")
        assertTrue("Create a valid preferences parent before constructing the fixture", blockedParent.mkdir())
        val preferences = FixtureSharedPreferences(File(blockedParent, "glafira_prefs.bin"))
        assertTrue("The fixture must start with a usable parent", blockedParent.isDirectory)
        assertTrue("Replace the already-open parent with a regular file to inject a persist failure",
            blockedParent.delete())
        blockedParent.writeText("not-a-directory")
        assertFalse("Persistence must fail when the parent path is not a directory",
            preferences.edit().putString("uncommitted", "must-not-leak").commit())
        assertFalse("Failed commits must not publish staged keys to fixture readers",
            preferences.contains("uncommitted"))
        assertNull(preferences.getString("uncommitted", null))
    }

    @Test fun fixturePreferenceDirectorySyncFailureRestoresPreviousSnapshot() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("sync-rollback")
        val initial = FixtureSharedPreferences(file)
        assertTrue(initial.edit().putString("state", "committed").commit())

        var failNextDirectorySync = true
        val failing = FixtureSharedPreferences(file) { directory ->
            if (failNextDirectorySync) {
                failNextDirectorySync = false
                throw java.io.IOException("injected directory fsync failure")
            }
            // The rollback path uses the real directory fsync, not this fault injector.
        }
        assertFalse(
            "A commit whose post-replacement directory sync fails must be rejected",
            failing.edit().putString("state", "uncommitted").commit()
        )
        assertEquals(
            "Reopening preferences must retain the last committed snapshot",
            "committed",
            FixtureSharedPreferences(file).getString("state", null)
        )
    }

    @Test fun fixturePreferenceCleanupSyncFailureKeepsDurablyCommittedSnapshot() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("cleanup-sync-commit")
        val initial = FixtureSharedPreferences(file)
        assertTrue(initial.edit().putString("state", "before").commit())

        var directorySyncCount = 0
        val preferences = FixtureSharedPreferences(file) {
            directorySyncCount += 1
            if (directorySyncCount == 2) {
                throw java.io.IOException("injected post-commit cleanup directory fsync failure")
            }
        }
        assertTrue(
            "Once PUBLISHED is durable, cleanup fsync failure must not report a failed commit",
            preferences.edit().putString("state", "committed").commit()
        )
        assertEquals("committed", preferences.getString("state", null))
        assertEquals("The post-commit cleanup directory sync was exercised", 2, directorySyncCount)
        assertEquals(
            "Reopened readers must observe the durably committed snapshot",
            "committed",
            FixtureSharedPreferences(file).getString("state", null)
        )
    }

    @Test fun fixturePreferencesRecoverPreparedSnapshotPublicationBeforeLoading() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("interrupted-transaction")
        assertTrue(FixtureSharedPreferences(file).edit().putString("state", "committed").commit())

        val parent = checkNotNull(file.parentFile)
        val backup = File(parent, ".${file.name}.previous")
        val journal = File(parent, ".${file.name}.transaction")
        assertTrue(file.copyTo(backup).exists())
        file.writeBytes(byteArrayOf(1, 2, 3))
        journal.writeText("PREPARED\nPRESENT")

        val recovered = FixtureSharedPreferences(file)
        assertEquals("committed", recovered.getString("state", null))
        assertFalse("Recovery must clear its transaction record", journal.exists())
        assertFalse("Recovery must clear its rollback image", backup.exists())
    }

    @Test fun fixturePreferencesDiscardUnjournaledBackupAfterInterruptedPrepare() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("interrupted-prepare-without-journal")
        assertTrue(FixtureSharedPreferences(file).edit().putString("state", "last-good").commit())
        val backup = File(checkNotNull(file.parentFile), ".${file.name}.previous")
        assertTrue(file.copyTo(backup).exists())

        val recovered = FixtureSharedPreferences(file)
        assertEquals("last-good", recovered.getString("state", null))
        assertFalse("An unjournaled backup from an interrupted prepare is reclaimed", backup.exists())
        assertTrue("The first write after recovery must succeed",
            recovered.edit().putString("next", "saved").commit())
        assertEquals("saved", FixtureSharedPreferences(file).getString("next", null))
    }

    @Test fun failedPriorPublishedCleanupDoesNotDowngradeAcknowledgedSnapshot() {
        val file = (context as IsolatedSnapshotContext).fixturePreferenceFile("published-cleanup-retry")
        val preferences = FixtureSharedPreferences(file)
        assertTrue(preferences.edit().putString("state", "acknowledged").commit())
        val parent = checkNotNull(file.parentFile)
        val backup = File(parent, ".${file.name}.previous")
        val journal = File(parent, ".${file.name}.transaction")
        assertTrue(backup.mkdir())
        File(backup, "preserve-until-recovery").writeText("canary")
        journal.writeText("PUBLISHED\nPRESENT")

        assertFalse("A failed retry of prior cleanup must not commit a later write",
            preferences.edit().putString("later", "must-retry").commit())
        assertEquals("PUBLISHED", journal.readLines(Charsets.UTF_8).first())
        assertEquals("The acknowledged in-memory snapshot remains visible",
            "acknowledged", preferences.getString("state", null))

        assertTrue(File(backup, "preserve-until-recovery").delete())
        assertTrue(backup.delete())
        assertTrue("A later retry completes the prior cleanup before writing",
            preferences.edit().putString("later", "saved").commit())
        val reopened = FixtureSharedPreferences(file)
        assertEquals("acknowledged", reopened.getString("state", null))
        assertEquals("saved", reopened.getString("later", null))
        assertFalse(journal.exists())
    }

    @Test fun missingTablesAreRejectedBeforeAnyReplacement() {
        store.enqueue(task("unchanged"))
        val portable = GlafiraPortableCoreSnapshot(store)
        portable.exportTo(snapshot)
        val invalid = JSONObject(snapshot.readText())
        invalid.getJSONObject("tables").remove("core_task_dependencies")
        assertThrows(IllegalArgumentException::class.java) { portable.restore(invalid) }
        assertNotNull(store.getTask("unchanged"))
    }
}
