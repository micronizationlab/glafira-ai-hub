package com.micronizationlab.glafira

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class GlafiraFileMaintenanceTest {
    @Test
    fun projectIdIndexExcludesDeletedIdsAndKeepsOtherProjects() {
        val projects = listOf(
            Project("active", "Active"),
            Project("deleted", "Deleted"),
            Project("built-in", "Built in")
        )

        assertEquals(setOf("active", "built-in"), activeProjectIds(projects, setOf("deleted")))
    }

    @Test
    fun projectCatalogGateSerializesMutationThroughUiPublication() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()

        val first = async {
            ProjectCatalogMutationGate.withExclusive {
                events += "first-mutation"
                firstEntered.complete(Unit)
                releaseFirst.await()
                events += "first-published"
            }
        }
        firstEntered.await()
        val second = async {
            ProjectCatalogMutationGate.withExclusive {
                events += "second-mutation"
                events += "second-published"
            }
        }
        yield()

        assertEquals(listOf("first-mutation"), events)
        releaseFirst.complete(Unit)
        first.await()
        second.await()

        assertEquals(
            listOf("first-mutation", "first-published", "second-mutation", "second-published"),
            events
        )
    }

    @Test
    fun draftRevisionIsSharedAcrossChatScreenLifetimes() {
        val historyKey = "draft-revision-test-${System.nanoTime()}"
        val firstScreen = ChatDraftRevisionRegistry.forChat(historyKey)
        val reopenedScreen = ChatDraftRevisionRegistry.forChat(historyKey)

        firstScreen.incrementAndGet()

        assertEquals(1L, reopenedScreen.get())
    }

    @Test
    fun saveDraftRejectsPersistedDeletionMarkerBeforePreferenceWrite() {
        val directory = java.nio.file.Files.createTempDirectory("glafira-draft-tombstone").toFile()
        try {
            val deletedIds = deletedProjectStore(directory).apply { write(setOf("deleted")) }.read { emptySet() }
            var preferenceWriteAttempted = false
            val failure = runCatching {
                persistDraftIfProjectActive("deleted", deletedIds) { preferenceWriteAttempted = true }
            }.exceptionOrNull()

            assertTrue("A deleted project must reject the production draft persistence guard", failure is IOException)
            assertFalse("Preferences must not be written for a deleted project", preferenceWriteAttempted)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun saveDraftPersistsForAnActiveProject() {
        var preferenceWriteAttempted = false
        persistDraftIfProjectActive("active", emptySet()) { preferenceWriteAttempted = true }
        assertTrue("An active project must reach the persistence operation", preferenceWriteAttempted)
    }

    @Test
    fun loadDraftDoesNotExposeStaleValueAfterProjectDeletion() {
        var preferenceReadAttempted = false
        val value = readDraftIfProjectActive("deleted", setOf("deleted")) {
            preferenceReadAttempted = true
            "stale draft"
        }

        assertEquals("", value)
        assertFalse("A deleted project's preference must not be read by a stale screen", preferenceReadAttempted)
    }

    @Test
    fun loadDraftReadsValueForAnActiveProject() {
        var preferenceReadAttempted = false
        val value = readDraftIfProjectActive("active", emptySet()) {
            preferenceReadAttempted = true
            "current draft"
        }

        assertEquals("current draft", value)
        assertTrue(preferenceReadAttempted)
    }

    @Test
    fun reentrantMaintenanceCallsCompleteOnTheOwningThread() {
        var entered = false

        GlafiraFileMaintenance.withExclusive {
            GlafiraFileMaintenance.withExclusive {
                entered = true
            }
        }

        assertTrue(entered)
    }

    @Test
    fun durableJsonFileSerializesConcurrentUpdatesThroughMaintenanceGate() {
        val directory = java.nio.file.Files.createTempDirectory("glafira-durable-update").toFile()
        val store = DurableJsonFile(
            java.io.File(directory, "counter.json"),
            decode = { it.toInt() },
            encode = { value: Int -> value.toString() }
        )
        val pool = Executors.newFixedThreadPool(4)
        try {
            val updates = (1..40).map {
                pool.submit { store.update({ 0 }) { current -> current + 1 } }
            }
            updates.forEach { it.get(15, TimeUnit.SECONDS) }
            assertEquals(40, store.read { 0 })
        } finally {
            pool.shutdownNow()
            directory.deleteRecursively()
        }
    }

    @Test
    fun contendedLockTimesOutWithinBoundAndDoesNotEnterProtectedBlock() {
        val pool = Executors.newSingleThreadExecutor()
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val enteredByWaiter = AtomicBoolean(false)
        try {
            val holder = pool.submit {
                GlafiraFileMaintenance.withExclusive {
                    acquired.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
            }
            assertTrue(acquired.await(2, TimeUnit.SECONDS))

            val started = System.nanoTime()
            val failure = runCatching {
                GlafiraFileMaintenance.withExclusive {
                    enteredByWaiter.set(true)
                }
            }.exceptionOrNull()
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

            assertTrue("Expected IOException but received $failure", failure is IOException)
            assertTrue("Lock wait exceeded 5.5 seconds: ${elapsedMillis}ms", elapsedMillis <= 5_500)
            assertFalse("Protected block must not run after timeout", enteredByWaiter.get())

            release.countDown()
            holder.get(2, TimeUnit.SECONDS)
            GlafiraFileMaintenance.withExclusive { enteredByWaiter.set(true) }
            assertTrue("Lock must remain usable after owner releases it", enteredByWaiter.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun interruptionRestoresInterruptFlagAndDoesNotEnterProtectedBlock() {
        val pool = Executors.newSingleThreadExecutor()
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val waiterStarted = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val interruptRestored = AtomicBoolean(false)
        val enteredByWaiter = AtomicBoolean(false)
        try {
            val holder = pool.submit {
                GlafiraFileMaintenance.withExclusive {
                    acquired.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
            }
            assertTrue(acquired.await(2, TimeUnit.SECONDS))

            val waiter = Thread {
                waiterStarted.countDown()
                try {
                    GlafiraFileMaintenance.withExclusive {
                        enteredByWaiter.set(true)
                    }
                } catch (error: Throwable) {
                    failure.set(error)
                    interruptRestored.set(Thread.currentThread().isInterrupted)
                }
            }
            waiter.start()
            assertTrue(waiterStarted.await(2, TimeUnit.SECONDS))
            val waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (waiter.state != Thread.State.TIMED_WAITING && System.nanoTime() < waitDeadline) {
                Thread.yield()
            }
            assertEquals("Waiter must be blocked in the timed lock acquisition", Thread.State.TIMED_WAITING, waiter.state)
            waiter.interrupt()
            waiter.join(2_000)

            assertFalse("Interrupted waiter should terminate promptly", waiter.isAlive)
            assertTrue("Expected IOException", failure.get() is IOException)
            assertNotNull(failure.get()?.cause)
            assertTrue("Original InterruptedException must be retained", failure.get()?.cause is InterruptedException)
            assertTrue("Interrupt status must be restored", interruptRestored.get())
            assertFalse("Protected block must not run after interruption", enteredByWaiter.get())

            release.countDown()
            holder.get(2, TimeUnit.SECONDS)
            GlafiraFileMaintenance.withExclusive { enteredByWaiter.set(true) }
            assertTrue(enteredByWaiter.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }


    @Test
    fun chatStorageQueuePreservesSubmissionOrderAcrossSuspendedScreenOperations() = runBlocking {
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val releaseFirst = CompletableDeferred<Unit>()
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())

        val oldScreenWrite = ChatStorageQueue.submit {
            firstStarted.countDown()
            releaseFirst.await()
            order += "old-screen"
        }
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

        // A reopened screen submits after the disposed screen's suspended write.
        val reopenedScreenWrite = ChatStorageQueue.submit {
            secondStarted.countDown()
            order += "reopened-screen"
        }

        assertFalse("second task must not enter while the first task is suspended", secondStarted.await(100, TimeUnit.MILLISECONDS))
        releaseFirst.complete(Unit)
        oldScreenWrite.get(2, TimeUnit.SECONDS)
        reopenedScreenWrite.get(2, TimeUnit.SECONDS)
        assertTrue(secondStarted.await(2, TimeUnit.SECONDS))

        assertEquals(listOf("old-screen", "reopened-screen"), order.toList())
    }

    @Test
    fun chatDraftSaveQueueCoalescesOnlyAdjacentQueuedEdits() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val latestSaved = CountDownLatch(1)
        val saved = java.util.Collections.synchronizedList(mutableListOf<String>())
        val key = "draft-coalesce-${System.nanoTime()}"

        val blocker = ChatStorageQueue.submit {
            firstStarted.countDown()
            check(releaseFirst.await(2, TimeUnit.SECONDS))
        }
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

        ChatStorageQueue.submitDraft(key) { saved += "intermediate" }
        ChatStorageQueue.submitDraft(key) {
            saved += "latest"
            latestSaved.countDown()
        }

        releaseFirst.countDown()
        blocker.get(2, TimeUnit.SECONDS)
        assertTrue(latestSaved.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("latest"), saved.toList())
    }

    @Test
    fun chatDraftSavesDoNotCrossAnInterveningReadBarrier() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val completed = CountDownLatch(3)
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val key = "draft-barrier-${System.nanoTime()}"

        val blocker = ChatStorageQueue.submit {
            firstStarted.countDown()
            check(releaseFirst.await(2, TimeUnit.SECONDS))
        }
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

        ChatStorageQueue.submitDraft(key) { events += "before-read"; completed.countDown() }
        val read = ChatStorageQueue.submit { events += "read"; completed.countDown() }
        ChatStorageQueue.submitDraft(key) { events += "after-read"; completed.countDown() }

        releaseFirst.countDown()
        blocker.get(2, TimeUnit.SECONDS)
        read.get(2, TimeUnit.SECONDS)
        assertTrue(completed.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("before-read", "read", "after-read"), events.toList())
    }

    @Test
    fun cancellingQueuedHistorySnapshotRemovesItBeforeChatClear() {
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val staleReadEntered = CountDownLatch(1)
        val clearEntered = CountDownLatch(1)

        val blocker = ChatStorageQueue.submit {
            blockerStarted.countDown()
            check(releaseBlocker.await(2, TimeUnit.SECONDS))
        }
        assertTrue(blockerStarted.await(2, TimeUnit.SECONDS))

        val staleRead = ChatStorageQueue.submitRead {
            staleReadEntered.countDown()
            "obsolete snapshot"
        }
        val clear = ChatStorageQueue.submit { clearEntered.countDown() }
        assertTrue("queued snapshot should be cancellable", staleRead.cancel(false))

        releaseBlocker.countDown()
        blocker.get(2, TimeUnit.SECONDS)
        clear.get(2, TimeUnit.SECONDS)
        assertTrue("chat clear must run after the blocker", clearEntered.await(2, TimeUnit.SECONDS))
        assertFalse("cancelled obsolete snapshot must be removed from the queue", staleReadEntered.await(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun cancellingChatStorageWaiterDoesNotCancelQueuedOperation() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val future = ChatStorageQueue.submit {
            started.countDown()
            check(release.await(2, TimeUnit.SECONDS))
            completed.countDown()
            true
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))

        val waiterBlocked = CountDownLatch(1)
        val observed = object : java.util.concurrent.Future<Boolean> by future {
            override fun get(): Boolean {
                waiterBlocked.countDown()
                return future.get()
            }
        }
        val waiter = async(kotlinx.coroutines.Dispatchers.IO) { awaitChatStorage(observed) }
        assertTrue("waiter must enter Future.get before cancellation", waiterBlocked.await(2, TimeUnit.SECONDS))
        waiter.cancel()
        runCatching { waiter.await() }
        assertFalse("cancelling the waiter must not cancel the queued operation", future.isCancelled)

        release.countDown()
        assertTrue("queued storage action must continue after its screen waiter is cancelled", completed.await(2, TimeUnit.SECONDS))
        assertTrue(future.get(2, TimeUnit.SECONDS))
    }

    @Test
    fun blockFailureStillReleasesMaintenanceLock() {
        val expected = IllegalStateException("test failure")
        val actual = runCatching {
            GlafiraFileMaintenance.withExclusive { throw expected }
        }.exceptionOrNull()

        assertEquals(expected, actual)
        val otherThread = Executors.newSingleThreadExecutor()
        try {
            // A different thread prevents reentrancy from hiding a leaked lock hold.
            otherThread.submit { GlafiraFileMaintenance.withExclusive { } }.get(2, TimeUnit.SECONDS)
        } finally {
            otherThread.shutdownNow()
        }
    }
}
