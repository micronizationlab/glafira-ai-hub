package com.micronizationlab.glafira

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingDeliveryInstrumentedTest {
    private lateinit var root: File
    private lateinit var cache: File
    private lateinit var files: File
    private lateinit var noBackup: File
    private lateinit var context: Context

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val candidateRoot = File(app.cacheDir, "pending-delivery-${java.util.UUID.randomUUID()}")
        check(candidateRoot.mkdir())
        root = candidateRoot
        cache = File(root, "cache").apply { check(mkdir()) }
        files = File(root, "files").apply { check(mkdir()) }
        noBackup = File(root, "no-backup").apply { check(mkdir()) }
        context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = cache
            override fun getFilesDir(): File = files
            override fun getNoBackupFilesDir(): File = noBackup
        }
    }

    @After
    fun tearDown() {
        if (!::root.isInitialized) return
        val rootPath = root.toPath()
        if (!Files.exists(rootPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        // Dispatch must never follow, unlink, or modify a symlink. Teardown may unlink
        // this fixture link itself, without following or changing its target.
        Files.walkFileTree(rootPath, object : SimpleFileVisitor<Path>() {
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

    @Test
    fun offlineDispatchDoesNotConstructOrReadTheQueueStore() = runBlocking {
        val pending = PendingMessage(
            projectId = "project-offline",
            agentName = "ГЛАФИРА",
            text = "Офлайн-доставка",
            time = "11:59"
        )
        var filesDirCalls = 0
        var claimCalls = 0
        var providerCalls = 0
        val offlineContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                filesDirCalls++
                throw java.io.IOException("offline dispatch must not touch queue storage")
            }
        }

        executePendingMessage(
            context = offlineContext,
            pending = pending,
            prompt = "test",
            networkAvailableProvider = { false },
            claimPending = { _, _ ->
                claimCalls++
                null
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("offline preflight must not construct/read the queue store", 0, filesDirCalls)
        assertEquals(0, claimCalls)
        assertEquals(0, providerCalls)
    }

    @Test
    fun preflightExceptionDoesNotOpenQueueOrWriteQueueDiagnostic() = runBlocking {
        val pending = PendingMessage(
            projectId = "project-preflight-failure",
            agentName = "ГЛАФИРА",
            text = "Ошибка предварительной проверки",
            time = "12:00"
        )
        var filesDirCalls = 0
        var claimCalls = 0
        var providerCalls = 0
        val failingContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                filesDirCalls++
                throw java.io.IOException("filesDir must remain unopened during preflight")
            }
        }

        executePendingMessage(
            context = failingContext,
            pending = pending,
            prompt = "test",
            networkAvailableProvider = { throw java.io.IOException("connectivity preflight failed") },
            claimPending = { _, _ ->
                claimCalls++
                null
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("connectivity preflight failure must not resolve queue filesDir", 0, filesDirCalls)
        assertEquals(0, claimCalls)
        assertEquals(0, providerCalls)

        val recoveryFailureContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context {
                throw java.io.IOException("restore application-context preflight failed")
            }
            override fun getFilesDir(): File {
                filesDirCalls++
                throw java.io.IOException("filesDir must remain unopened during restore preflight")
            }
        }
        executePendingMessage(
            context = recoveryFailureContext,
            pending = pending,
            prompt = "test",
            networkCheckPassed = true,
            claimPending = { _, _ ->
                claimCalls++
                null
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("restore preflight failure must not resolve queue filesDir", 0, filesDirCalls)
        assertEquals(0, claimCalls)
        assertEquals(0, providerCalls)
        assertTrue("preflight failures must not create queue storage diagnostics", !File(files, "storage_diagnostics.log").exists())
    }

    @Test
    fun symlinkedJournalWithoutPendingMarkerBlocksRealDispatchBeforeClaim() = runBlocking {
        val target = File(root, "journal-target").apply { check(mkdir()) }
        val sentinel = File(target, "owner-data.bin")
        val original = byteArrayOf(0, 1, 2, 3, 0x7f, -1)
        sentinel.writeBytes(original)
        val journal = File(noBackup, "glafira-restore-journal")
        Files.createSymbolicLink(journal.toPath(), target.toPath())

        val pending = PendingMessage(
            projectId = "project-one",
            agentName = "ГЛАФИРА",
            text = "Проверка блокировки",
            time = "12:00"
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        val filesBefore = files.listFiles().orEmpty().associate { it.name to it.readBytes() }
        var filesDirCalls = 0
        val blockedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                filesDirCalls++
                return files
            }
        }
        var claimCalls = 0
        var providerCalls = 0

        executePendingMessage(
            context = blockedContext,
            pending = pending,
            prompt = "test",
            networkCheckPassed = true,
            claimPending = { queue, id ->
                claimCalls++
                queue.claim(id)
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("recovery guard must stop before queue claim/provider dispatch", 0, claimCalls)
        assertEquals("recovery preflight must not resolve filesDir before blocking", 0, filesDirCalls)
        assertEquals("provider must not be called for unsafe recovery", 0, providerCalls)
        assertEquals(PendingDeliveryState.QUEUED, store.all().single().state)
        assertEquals("blocked dispatch must not create history/result files", filesBefore.keys, files.listFiles().orEmpty().map { it.name }.toSet())
        filesBefore.forEach { (name, bytes) -> assertArrayEquals(bytes, File(files, name).readBytes()) }
        assertTrue(Files.isSymbolicLink(journal.toPath()))
        assertArrayEquals(original, sentinel.readBytes())
    }

    @Test
    fun absentJournalAllowsNormalDispatchToReachClaimBoundary() = runBlocking {
        val expectedPrompt = "persisted system prompt, distinct from fallback"
        val expectedProvider = ProviderId.values().first { it != ProviderId.GIGACHAT }
        val pending = PendingMessage(
            projectId = "project-two",
            agentName = "ГЛАФИРА",
            text = "Обычная доставка",
            time = "12:01",
            providerId = expectedProvider.name,
            systemPrompt = expectedPrompt
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        var providerCalls = 0
        var receivedPrompt: String? = null
        var receivedProvider: ProviderId? = null
        var receivedClaim: PendingMessage? = null
        var receivedHistory: List<Msg> = emptyList()
        val conversationKey = "${pending.projectId}_${pending.agentName}"
        historyStore(files, conversationKey).update({ emptyList() }) {
            listOf(
                Msg("earlier user turn", true, "11:58", "2026-12-02", "prior-user-turn"),
                Msg("earlier assistant turn", false, "11:59", "2026-12-02", "prior-assistant-turn")
            )
        }

        executePendingMessage(
                context = context,
                pending = pending,
                prompt = "fallback prompt must not replace persisted prompt",
                networkCheckPassed = true,
                providerCall = { _, claimed, provider, history, effectivePrompt ->
                    providerCalls++
                    receivedClaim = claimed
                    receivedProvider = provider
                    receivedPrompt = effectivePrompt
                    receivedHistory = history
                    AiProviderResult.Success("deterministic provider result")
                }
        )

        assertEquals("normal dispatch reaches the provider exactly once", 1, providerCalls)
        assertEquals("provider receives the non-fallback queued provider", expectedProvider, receivedProvider)
        assertEquals("provider receives the pending message's persisted system prompt", expectedPrompt, receivedPrompt)
        val claim = checkNotNull(receivedClaim)
        assertEquals(pending.id, claim.id)
        assertEquals("provider receives the durable in-flight claim", PendingDeliveryState.IN_FLIGHT, claim.state)
        assertEquals("claim attempt is persisted before provider invocation", 1, claim.attempts)
        assertTrue("claim is bound to a non-empty session", claim.session.isNotBlank())
        assertEquals(
            "provider receives all earlier turns and the pending message in conversation order",
            listOf("earlier user turn", "earlier assistant turn", pending.text),
            receivedHistory.map { it.text }
        )
        assertEquals(listOf(true, false, true), receivedHistory.map { it.isUser })
        assertEquals(
            listOf("prior-user-turn", "prior-assistant-turn", pending.id),
            receivedHistory.map { it.operationId }
        )
        val completed = store.all().single()
        assertEquals(PendingDeliveryState.COMPLETED, completed.state)
        assertEquals("deterministic provider result", completed.result)
    }

    @Test
    fun claimTimeoutBeforeClaimLeavesPendingQueuedAndSkipsProvider() = runBlocking {
        val pending = PendingMessage(
            projectId = "project-timeout",
            agentName = "ГЛАФИРА",
            text = "Проверка тайм-аута блокировки",
            time = "12:03"
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        var claimCalls = 0
        var providerCalls = 0

        executePendingMessage(
            context = context,
            pending = pending,
            prompt = "test",
            networkCheckPassed = true,
            recoveryCheckPassed = true,
            claimPending = { _, _ ->
                claimCalls++
                throw java.io.IOException("File-maintenance lock timed out before claim")
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("claim must be attempted exactly once", 1, claimCalls)
        assertEquals("provider must not run when queue claim fails", 0, providerCalls)
        assertEquals("failure before claim must leave the durable item queued", PendingDeliveryState.QUEUED, store.all().single().state)
        val diagnostics = File(files, "storage_diagnostics.log")
        assertTrue("pre-claim storage failure must be diagnosed", diagnostics.isFile)
        assertTrue(
            "diagnostic must identify the queue and IOException",
            diagnostics.readText().contains("pending_queue.json queue_delivery_IOException")
        )
    }

    @Test
    fun preClaimFailureCannotQuarantineAnotherInvocationsActiveClaim() = runBlocking {
        val pending = PendingMessage(
            projectId = "project-overlap",
            agentName = "ГЛАФИРА",
            text = "Проверка чужого захвата",
            time = "12:05"
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        val activeClaim = checkNotNull(store.claim(pending.id))
        var claimCalls = 0
        var providerCalls = 0

        executePendingMessage(
            context = context,
            pending = pending,
            prompt = "test",
            networkCheckPassed = true,
            recoveryCheckPassed = true,
            claimPending = { _, _ ->
                claimCalls++
                throw java.io.IOException("Competing pre-claim lock timeout")
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("competing claim callback is invoked exactly once", 1, claimCalls)
        assertEquals(0, providerCalls)
        assertEquals(
            "a pre-claim failure must not change another invocation's exact active claim",
            activeClaim,
            store.all().single()
        )
    }

    @Test
    fun cancellationRetainsStorageFailureWhenUnknownOutcomeCannotBeSaved() = runBlocking {
        val pending = PendingMessage(
            projectId = "project-cancel-storage-failure",
            agentName = "ГЛАФИРА",
            text = "Отмена при ошибке записи результата",
            time = "12:06"
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        val expectedCancellation = java.util.concurrent.CancellationException("provider request cancelled after dispatch")
        val expectedStorageFailure = java.io.IOException("injected unknown-outcome persistence failure")
        var caught: java.util.concurrent.CancellationException? = null

        try {
            executePendingMessage(
                context = context,
                pending = pending,
                prompt = "test",
                networkCheckPassed = true,
                markCancellationOutcome = { _, _ ->
                    throw expectedStorageFailure
                },
                providerCall = { _, _, _, _, _ ->
                    throw expectedCancellation
                }
            )
        } catch (cancelled: java.util.concurrent.CancellationException) {
            caught = cancelled
        }

        val cancellation = checkNotNull(caught) { "The original provider cancellation must be preserved." }
        assertSame("the exact provider cancellation instance must be rethrown", expectedCancellation, cancellation)
        assertTrue(
            "the exact injected persistence failure is attached to the original cancellation",
            cancellation.suppressed.any { it === expectedStorageFailure }
        )
        val diagnostics = File(files, "storage_diagnostics.log")
        assertTrue("A best-effort diagnostic is recorded for the failed outcome write", diagnostics.isFile)
        assertTrue(diagnostics.readText().contains("cancellation_outcome_IOException"))
        assertEquals(
            "The claimed delivery remains in-flight when its outcome cannot be persisted",
            PendingDeliveryState.IN_FLIGHT,
            store.all().single().state
        )
    }

    @Test
    fun existingEmptyJournalDirectoryBlocksBeforeQueueClaim() = runBlocking {
        val journal = File(noBackup, "glafira-restore-journal").apply { check(mkdir()) }
        assertTrue(journal.isDirectory)
        assertTrue(journal.listFiles().isNullOrEmpty())
        val pending = PendingMessage(
            projectId = "project-empty-journal",
            agentName = "ГЛАФИРА",
            text = "Пустой каталог журнала",
            time = "12:04"
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        val filesBefore = files.listFiles().orEmpty().associate { it.name to it.readBytes() }
        var filesDirCalls = 0
        val blockedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                filesDirCalls++
                return files
            }
        }
        var claimCalls = 0
        var providerCalls = 0

        executePendingMessage(
            context = blockedContext,
            pending = pending,
            prompt = "test",
            networkCheckPassed = true,
            claimPending = { queue, id ->
                claimCalls++
                queue.claim(id)
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals("any existing journal directory blocks before queue claim", 0, claimCalls)
        assertEquals("empty-journal recovery block must precede filesDir access", 0, filesDirCalls)
        assertEquals("provider must not run while a journal directory exists", 0, providerCalls)
        assertEquals(PendingDeliveryState.QUEUED, store.all().single().state)
        assertEquals(filesBefore.keys, files.listFiles().orEmpty().map { it.name }.toSet())
        filesBefore.forEach { (name, bytes) -> assertArrayEquals(bytes, File(files, name).readBytes()) }
        assertTrue(journal.isDirectory)
        assertTrue(journal.listFiles().isNullOrEmpty())
    }

    @Test
    fun ordinaryPendingMarkerBlocksBeforeQueueClaim() = runBlocking {
        val journal = File(noBackup, "glafira-restore-journal").apply { check(mkdir()) }
        File(journal, "restore.pending").writeText("GLAFIRA_RESTORE_PENDING_V1")
        val pending = PendingMessage(
            projectId = "project-three",
            agentName = "ГЛАФИРА",
            text = "Маркер восстановления",
            time = "12:02"
        )
        val store = PendingMessageStore(files).apply { add(pending) }
        val filesBefore = files.listFiles().orEmpty().associate { it.name to it.readBytes() }
        var filesDirCalls = 0
        val blockedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                filesDirCalls++
                return files
            }
        }
        var claimCalls = 0
        var providerCalls = 0

        executePendingMessage(
            context = blockedContext,
            pending = pending,
            prompt = "test",
            networkCheckPassed = true,
            claimPending = { queue, id ->
                claimCalls++
                queue.claim(id)
            },
            providerCall = { _, _, _, _, _ ->
                providerCalls++
                AiProviderResult.Success("must-not-be-produced")
            }
        )

        assertEquals(0, claimCalls)
        assertEquals("pending-marker recovery block must precede filesDir access", 0, filesDirCalls)
        assertEquals(0, providerCalls)
        assertEquals(PendingDeliveryState.QUEUED, store.all().single().state)
        assertEquals(filesBefore.keys, files.listFiles().orEmpty().map { it.name }.toSet())
        filesBefore.forEach { (name, bytes) -> assertArrayEquals(bytes, File(files, name).readBytes()) }
    }
}
