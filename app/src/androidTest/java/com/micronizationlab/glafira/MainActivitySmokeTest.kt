package com.micronizationlab.glafira

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.SharedPreferences
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {
    private lateinit var preferences: android.content.SharedPreferences
    private var originalBiometric = false
    private var originalBiometricPresent = false
    private var preferenceCaptured = false
    private var teardownObserved = false

    @get:Rule
    val teardownAssertion = object : TestRule {
        override fun apply(base: Statement, description: Description): Statement = object : Statement() {
            override fun evaluate() {
                var primaryFailure: Throwable? = null
                try {
                    base.evaluate()
                } catch (failure: Throwable) {
                    primaryFailure = failure
                }
                if (description.methodName == "startupDiagnosticsRetainGatesWhenSafeHierarchyCaptureFails") {
                    try {
                        assertTrue("JUnit @After must execute the real biometric restoration", teardownObserved)
                        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
                            .getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
                        assertEquals("JUnit teardown must restore the original preference presence",
                            originalBiometricPresent, prefs.contains("biometric_enabled"))
                        if (originalBiometricPresent) {
                            assertEquals("JUnit teardown must restore the original biometric value",
                                originalBiometric, prefs.getBoolean("biometric_enabled", false))
                        }
                    } catch (assertionFailure: Throwable) {
                        if (primaryFailure == null) primaryFailure = assertionFailure
                        else primaryFailure!!.addSuppressed(assertionFailure)
                    }
                }
                primaryFailure?.let { throw it }
            }
        }
    }

    @Before
    fun captureBiometricPreference() {
        teardownObserved = false
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        UiSmokeTestPreferenceLock.acquire()
        try {
            // Never clear the target app's restore journal from a smoke-test setup hook.
            // Real launches are guarded read-only; diagnostic fixtures use isolated directories.
            preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
            recoverInterruptedBiometricPreference(context, preferences)
            originalBiometricPresent = preferences.contains("biometric_enabled")
            originalBiometric = preferences.getBoolean("biometric_enabled", false)
            persistOriginalBiometricPreference(context, originalBiometric, originalBiometricPresent)
            preferenceCaptured = true
        } catch (failure: Throwable) {
            UiSmokeTestPreferenceLock.release()
            throw failure
        }
    }

    @After
    fun restoreBiometricPreference() {
        if (!preferenceCaptured) return
        try {
            restoreBiometricPreferenceAndRelock(
                InstrumentationRegistry.getInstrumentation().targetContext,
                preferences,
                originalBiometric,
                originalBiometricPresent
            )
            teardownObserved = true
        } finally {
            preferenceCaptured = false
            UiSmokeTestPreferenceLock.release()
        }
    }

    private fun clickFresh(device: UiDevice, selector: BySelector) {
        var lastStale: StaleObjectException? = null
        repeat(8) {
            val target = device.wait(Until.findObject(selector), 2_000) ?: return@repeat
            try {
                target.click()
                return
            } catch (stale: StaleObjectException) {
                lastStale = stale
                SystemClock.sleep(120)
            }
        }
        throw AssertionError("Accessibility node remained stale for selector: $selector", lastStale)
    }

    private class IsolatedDiagnosticContext(
        base: Context,
        private val root: File
    ) : ContextWrapper(base) {
        private val isolatedFiles = File(root, "files").apply { check(mkdirs()) }
        private val isolatedNoBackup = File(root, "no_backup").apply { check(mkdirs()) }
        private val isolatedCache = File(root, "cache").apply { check(mkdirs()) }

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = isolatedFiles
        override fun getNoBackupFilesDir(): File = isolatedNoBackup
        override fun getCacheDir(): File = isolatedCache
        override fun getApplicationInfo(): ApplicationInfo =
            ApplicationInfo(super.getApplicationInfo()).apply { dataDir = root.absolutePath }
    }

    private fun <T> withIsolatedDiagnosticContext(
        base: Context,
        cleanup: (File) -> Unit = { root ->
            if (root.exists()) check(root.deleteRecursively()) {
                "Could not remove the exclusively owned diagnostic fixture."
            }
        },
        block: (Context) -> T
    ): T {
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "glafira-ui-diagnostic-").toFile()
        var primaryFailure: Throwable? = null
        try {
            return block(IsolatedDiagnosticContext(base, root))
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                cleanup(root)
            } catch (cleanupFailure: Throwable) {
                if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanupFailure)
                else throw cleanupFailure
            }
        }
    }

    private inline fun <T> withBiometricPreference(
        context: Context,
        value: Boolean,
        block: () -> T
    ): T {
        val prefs = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val originalPresent = prefs.contains("biometric_enabled")
        val originalValue = prefs.getBoolean("biometric_enabled", false)
        check(prefs.edit().putBoolean("biometric_enabled", value).commit()) {
            "Could not set the isolated diagnostic biometric value."
        }
        var primaryFailure: Throwable? = null
        try {
            return block()
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                val editor = prefs.edit()
                if (originalPresent) editor.putBoolean("biometric_enabled", originalValue)
                else editor.remove("biometric_enabled")
                check(editor.commit()) { "Could not restore the original biometric preference." }
            } catch (cleanupFailure: Throwable) {
                if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanupFailure)
                else throw cleanupFailure
            }
        }
    }

    private fun prepareUnlockedHome(context: Context) {
        // launch() rechecks recovery evidence immediately before startActivity. Teardown
        // only finishes existing tasks; it never relaunches MainActivity.
        assertTrue(
            "Could not disable biometric lock for the home-screen smoke test",
            context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("biometric_enabled", false).commit()
        )
    }

    private fun launch(): UiDevice {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        prepareUnlockedHome(context)
        val intent = Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        )
        return withRecoveryLaunchGuard(context) {
            context.startActivity(intent)
            UiDevice.getInstance(instrumentation).also {
                awaitHomeScreen(it, context)
            }
        }
    }

    @Test
    fun homeScreenWaitFailureStillCollectsStartupDiagnostics() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        withBiometricPreference(targetContext, false) {
            withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
                val device = UiDevice.getInstance(instrumentation)
                val injectedFailure = IllegalStateException("injected accessibility wait failure")
                val failure = assertThrows(IllegalStateException::class.java) {
                    awaitHomeScreen(
                        device, diagnosticContext,
                        waitForWorkspace = { throw injectedFailure },
                        captureHierarchy = { "wait-failure-hierarchy" }
                    )
                }
                assertSame(injectedFailure, failure.cause)
                assertTrue(failure.message.orEmpty().contains("recoveryArtifact=false"))
                assertTrue(failure.message.orEmpty().contains("biometricPreference=false"))
                assertFalse("Diagnostic output must not expose injected exception text",
                    failure.message.orEmpty().contains("injected accessibility wait failure"))
                assertTrue("Wait failure must retain the captured hierarchy",
                    failure.message.orEmpty().contains("wait-failure-hierarchy"))
            }
        }
    }

    @Test
    fun hierarchySummaryDoesNotMarkExactNodeOrCharacterLimitsAsTruncated() {
        val nodeExact = formatHierarchySummary(
            lines = listOf("first", "second"),
            maximumNodes = 2,
            maximumCharacters = 256,
            nodesOmitted = false
        )
        assertEquals("firstsecond", nodeExact)
        assertFalse(nodeExact.contains("hierarchy summary bounded"))
        val contentThatFitsWithoutNotice = formatHierarchySummary(
            lines = listOf("x".repeat(170)),
            maximumNodes = 2,
            maximumCharacters = 200,
            nodesOmitted = false
        )
        assertEquals(170, contentThatFitsWithoutNotice.length)
        assertFalse("Notice space must not be reserved when the full hierarchy fits",
            contentThatFitsWithoutNotice.contains("hierarchy summary bounded"))
        assertThrows(IllegalArgumentException::class.java) {
            formatHierarchySummary(emptyList(), maximumNodes = 2, maximumCharacters = 0, nodesOmitted = false)
        }
        val minimalNotice = "<hierarchy summary bounded; nodes=1>\n"
        val minimalBounded = formatHierarchySummary(
            lines = listOf("xyz"),
            maximumNodes = 1,
            maximumCharacters = minimalNotice.length + 1,
            nodesOmitted = true
        )
        assertEquals("x$minimalNotice", minimalBounded)
        assertEquals(minimalNotice.length + 1, minimalBounded.length)

        val notice = "<hierarchy summary bounded; nodes=2>\n"
        val characterExact = formatHierarchySummary(
            lines = listOf("ab", "cd"),
            maximumNodes = 2,
            maximumCharacters = notice.length + 4,
            nodesOmitted = false
        )
        assertEquals("abcd", characterExact)
        assertFalse(characterExact.contains("hierarchy summary bounded"))
    }

    @Test
    fun hierarchySummaryMarksOnlyActualNodeOrCharacterOmission() {
        val nodeOmitted = formatHierarchySummary(
            lines = listOf("first", "second", "third"),
            maximumNodes = 2,
            maximumCharacters = 256,
            nodesOmitted = false
        )
        assertTrue("Node cap must preserve the retained structural details", nodeOmitted.startsWith("firstsecond"))
        assertFalse("Nodes beyond the cap must not be emitted", nodeOmitted.contains("third"))
        assertTrue(nodeOmitted.endsWith("<hierarchy summary bounded; nodes=2>\n"))

        val characterLimit = "<hierarchy summary bounded; nodes=2>\n".length + 4
        val characterOmitted = formatHierarchySummary(
            lines = listOf("xx", "y".repeat(characterLimit - 1)),
            maximumNodes = 2,
            maximumCharacters = characterLimit,
            nodesOmitted = false
        )
        assertTrue(characterOmitted.endsWith("<hierarchy summary bounded; nodes=2>\n"))
        assertEquals(4 + "<hierarchy summary bounded; nodes=2>\n".length, characterOmitted.length)
    }

    @Test
    fun idleWaitFailureIsReportedAndAccessibilityFailureRemainsCause() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        withBiometricPreference(targetContext, false) {
            withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
                val device = UiDevice.getInstance(instrumentation)
                val idleFailure = IllegalStateException("injected idle timeout")
                val accessibilityFailure = IllegalArgumentException("injected accessibility failure")

                val failure = assertThrows(IllegalStateException::class.java) {
                    awaitHomeScreen(
                        device = device,
                        context = diagnosticContext,
                        waitForIdle = { throw idleFailure },
                        waitForWorkspace = { throw accessibilityFailure },
                        captureHierarchy = { "dual-wait-hierarchy" }
                    )
                }

                assertSame(accessibilityFailure, failure.cause)
                assertTrue("The idle failure must remain attached when both waits fail",
                    failure.suppressed.any { it === idleFailure })
                assertTrue("Wait failure must retain the captured hierarchy",
                    failure.message.orEmpty().contains("dual-wait-hierarchy"))
                assertTrue(failure.message.orEmpty().contains("idle=error: IllegalStateException"))
                assertFalse("Diagnostic output must not expose the idle exception message",
                    failure.message.orEmpty().contains("injected idle timeout"))
                assertTrue(failure.message.orEmpty().contains("accessibility=error: IllegalArgumentException"))
                assertFalse("Diagnostic output must not expose the accessibility exception message",
                    failure.message.orEmpty().contains("injected accessibility failure"))
            }
        }
    }

    @Test
    fun idleTimeoutRemainsTheCauseWhenWorkspaceSelectorTimesOut() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        withBiometricPreference(targetContext, false) {
            withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
                val idleFailure = java.util.concurrent.TimeoutException("injected idle wait timeout")
                val failure = assertThrows(IllegalStateException::class.java) {
                    awaitHomeScreen(
                        UiDevice.getInstance(instrumentation),
                        diagnosticContext,
                        waitForIdle = { throw idleFailure },
                        waitForWorkspace = { false },
                        captureHierarchy = { "idle-timeout-hierarchy" }
                    )
                }
                assertSame(idleFailure, failure.cause)
                assertTrue(failure.message.orEmpty().contains("idle=error: TimeoutException"))
                assertFalse("Diagnostic output must not expose the idle exception message",
                    failure.message.orEmpty().contains("injected idle wait timeout"))
                assertTrue(failure.message.orEmpty().contains("accessibility=timed out"))
                assertTrue("Wait failure must retain the captured hierarchy",
                    failure.message.orEmpty().contains("idle-timeout-hierarchy"))
            }
        }
    }

    @Test
    fun recoveryDiagnosticsRemainReadOnlyAndSafeHierarchyOmitsKnownWindowText() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val device = launch()
        val knownText = "ГЛАФИРА"
        val knownDescription = "Открыть очередь задач"
        assertTrue("Known text fixture must be visible before hierarchy capture", device.hasObject(By.text(knownText)))
        assertTrue("Known description fixture must be visible before hierarchy capture",
            device.hasObject(By.descContains(knownDescription)))
        withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
            val journal = File(diagnosticContext.noBackupFilesDir, "absent-journal")
            val snapshot = File(diagnosticContext.filesDir, "absent-snapshot")
            val registry = File(diagnosticContext.noBackupFilesDir, "absent-registry.json")
            val cleanupMarker = File(diagnosticContext.noBackupFilesDir, "absent-cleanup.pending")
            val stale = File(diagnosticContext.cacheDir, "glafira-rollback-recovery-ui-diagnostic.tmp")
            assertTrue("The diagnostic fixture must be exclusively created", stale.createNewFile())
            stale.writeText("diagnostic fixture must remain unchanged")
            val recoveryState = {
                recoveryPendingForDiagnostics(
                    diagnosticContext,
                    journalDirectory = journal,
                    snapshotDirectory = snapshot,
                    registryFile = registry,
                    cleanupMarkerFile = cleanupMarker,
                    filesDirectory = diagnosticContext.filesDir,
                    cacheDirectory = diagnosticContext.cacheDir
                )
            }
            assertTrue(
                "An isolated matching rollback temp alone must report pending recovery",
                recoveryState()
            )
            val formattedDiagnostics = collectHomeScreenDiagnostics(
                device,
                targetContext,
                captureHierarchy = { captureSafeWindowHierarchy() },
                recoveryState = recoveryState
            )
            assertTrue(
                "Formatted startup diagnostics must report actual pending recovery, not a hard-coded false",
                formattedDiagnostics.contains("recoveryArtifact=true")
            )
            assertTrue(
                "The successful in-memory hierarchy capture must be included in diagnostics",
                formattedDiagnostics.contains("children=")
            )
            assertFalse("Collected diagnostics must not expose known visible text",
                formattedDiagnostics.contains(knownText))
            assertFalse("Collected diagnostics must not expose known accessibility descriptions",
                formattedDiagnostics.contains(knownDescription))
            assertTrue("Read-only diagnostics must preserve the regular rollback temp file", stale.isFile)
            assertEquals("diagnostic fixture must remain unchanged",
                "diagnostic fixture must remain unchanged", stale.readText())
            val hierarchy = captureSafeWindowHierarchy()
            assertFalse("A real active window must be traversed, not replaced by the no-root fallback",
                hierarchy.contains("<no active accessibility root>"))
            assertTrue("Captured hierarchy must contain structural node data", hierarchy.contains("children="))
            assertFalse("Known visible text must not enter diagnostics", hierarchy.contains(knownText))
            assertFalse("Known accessibility description must not enter diagnostics", hierarchy.contains(knownDescription))
        }
    }

    @Test
    fun interruptedBiometricPreferenceIsRecoveredBeforeTheNextSmokeTest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val state = context.getSharedPreferences("glafira_ui_smoke_recovery", Context.MODE_PRIVATE)
        val originalPresent = preferences.contains("biometric_enabled")
        val original = preferences.getBoolean("biometric_enabled", false)
        var primaryFailure: Throwable? = null
        try {
            assertTrue("The @Before hook persisted the real original preference", state.getBoolean("pending", false))
            assertTrue(preferences.edit().putBoolean("biometric_enabled", !original).commit())
            recoverInterruptedBiometricPreference(context, preferences)
            assertEquals(original, preferences.getBoolean("biometric_enabled", false))
            assertEquals(originalPresent, preferences.contains("biometric_enabled"))
            assertFalse("Successful recovery clears the persisted snapshot", state.getBoolean("pending", false))

            persistOriginalBiometricPreference(context, original, originalPresent)
            val failingPreferences = object : SharedPreferences by preferences {
                override fun edit(): SharedPreferences.Editor {
                    val editor = preferences.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun commit(): Boolean = false
                    }
                }
            }
            var forceStopAfterPreferenceFailure = false
            assertThrows(IllegalStateException::class.java) {
                restoreBiometricPreferenceAndRelock(
                    context, failingPreferences, original, originalPresent,
                    forceStop = { forceStopAfterPreferenceFailure = true }
                )
            }
            assertTrue("A failed preference restore must stop the old Activity", forceStopAfterPreferenceFailure)
            assertTrue("Failed restoration must retain the original snapshot", state.getBoolean("pending", false))
            recoverInterruptedBiometricPreference(context, preferences)
            assertEquals(original, preferences.getBoolean("biometric_enabled", false))
            assertEquals(originalPresent, preferences.contains("biometric_enabled"))
            assertFalse(state.getBoolean("pending", false))
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                restoreBiometricPreferenceAndRelock(context, preferences, original, originalPresent)
            } catch (cleanup: Throwable) {
                if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
            }
        }
    }

    @Test
    fun interruptedRecoveryPreservesAnOriginallyAbsentBiometricPreference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val isolatedRecoveryStore = "glafira_ui_smoke_recovery_absent_fixture"
        val state = context.getSharedPreferences(isolatedRecoveryStore, Context.MODE_PRIVATE)
        val originalPresent = preferences.contains("biometric_enabled")
        val originalValue = preferences.getBoolean("biometric_enabled", false)
        try {
            assertTrue(preferences.edit().remove("biometric_enabled").commit())
            // Do not overwrite the @Before recovery snapshot: it owns the real pre-test
            // biometric value if instrumentation is interrupted during this synthetic case.
            persistOriginalBiometricPreference(
                context,
                false,
                originalBiometricPresent = false,
                recoveryStoreName = isolatedRecoveryStore
            )
            assertTrue(preferences.edit().putBoolean("biometric_enabled", true).commit())

            recoverInterruptedBiometricPreference(
                context,
                preferences,
                recoveryStoreName = isolatedRecoveryStore
            )

            assertFalse("Recovery must remove a key that was absent before the test",
                preferences.contains("biometric_enabled"))
            assertFalse("Successful recovery clears its persisted snapshot", state.getBoolean("pending", false))
        } finally {
            val editor = preferences.edit()
            if (originalPresent) editor.putBoolean("biometric_enabled", originalValue)
            else editor.remove("biometric_enabled")
            check(editor.commit())
            check(state.edit().clear().commit())
        }
    }

    @Test
    fun hierarchyTruncationNoticeIsPreservedWithinCharacterLimit() {
        val device = launch()
        assertTrue("Home window must expose at least one child for the truncation fixture",
            device.hasObject(By.descContains("Открыть очередь задач")))
        val markerLength = "<hierarchy summary bounded; nodes=1>\n".length
        val minimumCapture = captureSafeWindowHierarchy(
            maximumNodes = 1,
            maximumCharacters = markerLength + 1
        )
        val retainedStructure = minimumCapture.removeSuffix("<hierarchy summary bounded; nodes=1>\n")
        assertEquals("The minimum valid capture must retain exactly one structural character",
            1, retainedStructure.length)
        assertTrue("The minimum valid capture must retain a non-empty structural character",
            retainedStructure.isNotEmpty())
        assertTrue("The minimum valid capture must retain its truncation notice",
            minimumCapture.endsWith("<hierarchy summary bounded; nodes=1>\n"))
        assertEquals(markerLength + 1, minimumCapture.length)
        val maximumCharacters = 200
        val hierarchy = captureSafeWindowHierarchy(maximumNodes = 1, maximumCharacters = maximumCharacters)
        assertTrue("Truncated hierarchy must retain an explicit notice: $hierarchy",
            hierarchy.contains("<hierarchy summary bounded; nodes=1>"))
        assertTrue("The node cap must preserve structural details before the notice: $hierarchy",
            hierarchy.contains("children="))
        assertFalse("The node count must not be duplicated in the truncation notice",
            hierarchy.contains("nodes=nodes="))
        assertTrue("Hierarchy output must respect its configured character bound",
            hierarchy.length <= maximumCharacters)
    }

    @Test
    fun hierarchySummaryPreservesDistinctFirstAndLastRetainedNodeIds() {
        val summary = formatHierarchySummary(
            lines = listOf(
                "<node node-id=\"first\"/>",
                "<node node-id=\"middle\"/>",
                "<node node-id=\"last\"/>",
                "<node node-id=\"omitted\"/>"
            ),
            maximumNodes = 3,
            maximumCharacters = 256,
            nodesOmitted = true
        )
        assertTrue("The first retained node must survive the bounded summary", summary.contains("node-id=\"first\""))
        assertTrue("The last retained node must survive the bounded summary", summary.contains("node-id=\"last\""))
        assertFalse("Nodes beyond the configured cap must not be emitted", summary.contains("node-id=\"omitted\""))
        assertTrue("The bounded summary must report omitted nodes",
            summary.contains("<hierarchy summary bounded; nodes=3>"))
    }

    @Test
    fun hierarchySummaryMarksFinalNonEmptyLineOmittedAtExactBodyBoundary() {
        val maximumNodes = 2
        val noticeReserve = "<hierarchy summary bounded; nodes=2>\n".length
        val maximumCharacters = noticeReserve + 2
        val summary = formatHierarchySummary(
            lines = listOf("ab", "c".repeat(maximumCharacters)),
            maximumNodes = maximumNodes,
            maximumCharacters = maximumCharacters,
            nodesOmitted = false
        )
        assertTrue("The omitted final line must be reported", summary.endsWith("<hierarchy summary bounded; nodes=1>\n"))
        assertTrue("Hierarchy output must remain within the configured bound", summary.length <= maximumCharacters)
    }

    @Test
    fun hierarchySummaryDoesNotHideLaterNonEmptyLineAfterEmptyBoundary() {
        val notice = "<hierarchy summary bounded; nodes=1>\n"
        val maximumCharacters = notice.length + 2
        val summary = formatHierarchySummary(
            lines = listOf("ab", "", "later".repeat(maximumCharacters)),
            maximumNodes = 3,
            maximumCharacters = maximumCharacters,
            nodesOmitted = false
        )
        assertTrue("A later non-empty line must make the summary report truncation",
            summary.endsWith(notice))
    }

    @Test
    fun recoveryDiagnosticScanFailureIsReportedAsErrorNotRecoveryEvidence() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
            val journal = File(diagnosticContext.noBackupFilesDir, "missing-journal")
            val cache = diagnosticContext.cacheDir
            val missingFilesDirectory = File(diagnosticContext.filesDir, "missing-files")
            val diagnostics = collectHomeScreenDiagnostics(
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),
                diagnosticContext,
                captureHierarchy = { "safe-hierarchy-fixture" },
                recoveryState = {
                    recoveryPendingForDiagnostics(
                        diagnosticContext,
                        journalDirectory = journal,
                        snapshotDirectory = File(diagnosticContext.filesDir, "snapshot"),
                        registryFile = File(diagnosticContext.noBackupFilesDir, "registry"),
                        cleanupMarkerFile = File(diagnosticContext.noBackupFilesDir, "cleanup-pending"),
                        filesDirectory = missingFilesDirectory,
                        cacheDirectory = cache
                    )
                }
            )
            assertTrue("Scan failure must be visible as an error: " + diagnostics,
                diagnostics.contains("recoveryArtifact=error:"))
            assertFalse("A scan failure is not proof that recovery is pending",
                diagnostics.contains("recoveryArtifact=true"))
        }
    }

    @Test
    fun biometricRestoreActuallyRevertsAChangedPreference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val changedValue = !originalBiometric
        assertTrue(preferences.edit().putBoolean("biometric_enabled", changedValue).commit())
        restoreBiometricPreferenceAndRelock(context, preferences, originalBiometric, originalBiometricPresent)
        assertEquals("The test must change the value before checking restoration",
            originalBiometric, preferences.getBoolean("biometric_enabled", false))
        assertEquals("Restoration must also preserve whether the preference existed",
            originalBiometricPresent, preferences.contains("biometric_enabled"))
    }

    @Test
    fun diagnosticFixtureCleanupFailurePreservesPrimaryFailureAndBiometricPreference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val primary = IllegalStateException("injected diagnostic body failure")
        val failure = assertThrows(IllegalStateException::class.java) {
            withBiometricPreference(context, !originalBiometric) {
                withIsolatedDiagnosticContext(
                    context,
                    cleanup = { root ->
                        if (root.exists()) check(root.deleteRecursively())
                        throw IOException("injected fixture cleanup failure")
                    }
                ) {
                    throw primary
                }
            }
        }
        assertSame("Cleanup must not replace the original diagnostic failure", primary, failure)
        assertTrue(
            "Fixture cleanup failure must remain attached as suppressed evidence",
            failure.suppressed.any {
                it is IOException && it.message == "injected fixture cleanup failure"
            }
        )
        assertEquals("The original biometric value must be restored after cleanup failure",
            originalBiometric, preferences.getBoolean("biometric_enabled", false))
        assertEquals("The original biometric preference presence must be restored",
            originalBiometricPresent, preferences.contains("biometric_enabled"))
    }

    @Test
    fun missingAccessibilityRootFallbackRespectsRequestedCharacterLimit() {
        val summary = noActiveAccessibilityRootSummary(7)
        assertEquals(7, summary.length)
        assertTrue(summary.length <= 7)
    }

    @Test
    fun startupDiagnosticsReportPendingRecoveryInsteadOfAlwaysReportingFalse() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
            val journal = File(diagnosticContext.noBackupFilesDir, "journal").apply { check(mkdir()) }
            val snapshot = File(diagnosticContext.filesDir, "snapshot")
            val registry = File(diagnosticContext.noBackupFilesDir, "registry.json")
            val files = diagnosticContext.filesDir
            val cache = diagnosticContext.cacheDir
            val marker = File(journal, "restore.pending")
            marker.writeText("GLAFIRA_RESTORE_ROLLBACK_V3")
            val recoveryState = {
                recoveryPendingForDiagnostics(
                    diagnosticContext,
                    journalDirectory = journal,
                    snapshotDirectory = snapshot,
                    registryFile = registry,
                    filesDirectory = files,
                    cacheDirectory = cache
                )
            }
            val diagnostics = collectHomeScreenDiagnostics(
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),
                diagnosticContext,
                waitStatus = "idle=completed, accessibility=timed out",
                captureHierarchy = { "safe-hierarchy-fixture" },
                recoveryState = recoveryState
            )
            assertTrue("Pending restore must be reflected in startup diagnostics: " + diagnostics,
                diagnostics.contains("recoveryArtifact=true") && diagnostics.contains("workspaceGate=unknown"))
            assertTrue("The isolated journal marker must remain unchanged", marker.isFile)
            assertEquals("GLAFIRA_RESTORE_ROLLBACK_V3", marker.readText())
        }
    }

    @Test
    fun startupDiagnosticsRetainGatesWhenSafeHierarchyCaptureFails() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val diagnosticsBiometric = !originalBiometric
        withBiometricPreference(targetContext, diagnosticsBiometric) {
            withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
                val diagnostics = collectHomeScreenDiagnostics(
                    UiDevice.getInstance(instrumentation),
                    diagnosticContext,
                    "idle=completed, accessibility=timed out",
                    captureHierarchy = { throw IllegalStateException("injected hierarchy capture failure") },
                    recoveryState = { false }
                )
                assertTrue("Recovery gate must be false in the isolated fixture: $diagnostics",
                    diagnostics.contains("recoveryArtifact=false") && diagnostics.contains("workspaceGate=unknown"))
                assertTrue("Biometric gate must reflect the changed fixture: $diagnostics",
                    diagnostics.contains("biometricPreference=$diagnosticsBiometric"))
                assertTrue(diagnostics.contains("wait=idle=completed, accessibility=timed out"))
                assertTrue(diagnostics.contains("hierarchy unavailable: IllegalStateException"))
                assertFalse("Diagnostic output must not expose exception text",
                    diagnostics.contains("injected hierarchy capture failure"))
            }
        }
        val preferences = targetContext.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        assertEquals("Diagnostic test must restore the original biometric value",
            originalBiometric, preferences.getBoolean("biometric_enabled", false))
        assertEquals("Diagnostic test must restore preference presence",
            originalBiometricPresent, preferences.contains("biometric_enabled"))
    }

    @Test
    fun chatWorkspaceProjectSelectorSwitchesAndDeleteCancelPreservesProject() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Could not install a temporary test provider key",
            saveProviderKey(context, ProviderId.OPENAI, "instrumentation-placeholder-key"))
        try {
            val device = launch()
            clickFresh(device, By.text("ГЛАФИРА"))
            assertTrue("Chat workspace did not open",
                device.wait(Until.hasObject(By.desc("Выбрать проект: Личное")), 10_000))

            clickFresh(device, By.desc("Выбрать проект: Личное"))
            assertTrue("Built-in VodorodAktiv project is missing from chat picker",
                device.wait(Until.hasObject(By.text("ВодородАктив")), 5_000))
            clickFresh(device, By.text("ВодородАктив"))
            assertTrue("Chat did not switch to VodorodAktiv",
                device.wait(Until.hasObject(By.desc("Выбрать проект: ВодородАктив")), 5_000))

            clickFresh(device, By.desc("Выбрать проект: ВодородАктив"))
            clickFresh(device, By.desc("Удалить проект: ВодородАктив"))
            assertTrue("Project delete confirmation did not open",
                device.wait(Until.hasObject(By.text("Удалить проект?")), 5_000))
            assertTrue("Delete confirmation does not identify the selected project",
                device.hasObject(By.text("Все чаты проекта «ВодородАктив» и его закрепления будут безвозвратно удалены.")))
            clickFresh(device, By.text("Отмена"))
            assertTrue("Cancelling deletion must preserve the selected project",
                device.wait(Until.hasObject(By.desc("Выбрать проект: ВодородАктив")), 5_000))
            clickFresh(device, By.text("←"))
            assertTrue("Chat back action did not return to the home screen",
                device.wait(Until.hasObject(By.descContains("Открыть очередь задач")), 5_000))
        } finally {
            saveProviderKey(context, ProviderId.OPENAI, "")
        }
    }

    @Test
    fun mainActivityLaunchesAndRemainsForegrounded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        prepareUnlockedHome(context)
        val scenario = withRecoveryLaunchGuard(context) {
            ActivityScenario.launch<MainActivity>(
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            )
        }
        try {
            scenario.onActivity { activity ->
                assertTrue("MainActivity unexpectedly finished", !activity.isFinishing)
                assertTrue("MainActivity unexpectedly destroyed", !activity.isDestroyed)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun taskQueueEntryOpensAndShowsAddTaskDialog() {
        val device = launch()
        device.findObject(By.descContains("Открыть очередь задач")).click()
        assertTrue("Task queue screen did not open",
            device.wait(Until.hasObject(By.text("ОЧЕРЕДЬ ЗАДАЧ")), 10_000))
        device.findObject(By.text("＋ ЗАДАЧА")).click()
        assertTrue("Add task dialog did not open",
            device.wait(Until.hasObject(By.text("Добавить задачу в очередь")), 10_000))
    }

    @Test
    fun councilEntryOpensAndItsActionButtonIsEnabled() {
        val device = launch()
        device.findObject(By.descContains("Открыть совет директоров")).click()
        assertTrue("Council screen did not open",
            device.wait(Until.hasObject(By.text("СОБРАТЬ СОВЕТ")), 10_000))
        val button = device.findObject(By.text("СОБРАТЬ СОВЕТ"))
        assertNotNull(button)
        assertTrue("Council action button is disabled", button.isEnabled)
        button.click()
        assertTrue("Empty-question guidance was not shown",
            device.wait(Until.hasObject(By.textContains("Сначала напиши вопрос")), 10_000))
    }

    @Test
    fun readOnlyRecoveryLaunchLeaseDoesNotAdvanceMaintenanceEpoch() {
        val epochBefore = GlafiraCoreMaintenanceGate.maintenanceEpoch
        withCoreMaintenanceReadOnlyLock {
            assertEquals("A read-only exclusive guard must preserve the recovery epoch",
                epochBefore, GlafiraCoreMaintenanceGate.maintenanceEpoch)
        }
        assertEquals("Leaving a read-only exclusive guard must not invalidate recovery",
            epochBefore, GlafiraCoreMaintenanceGate.maintenanceEpoch)
    }

    @Test
    fun pendingRestoreBlocksTheActualLaunchGuardWithoutDeletingItsJournal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        prepareUnlockedHome(context)
        val journal = File(context.noBackupFilesDir, "glafira-restore-journal")
        val pending = File(journal, "restore.pending")
        val markerValue = "GLAFIRA_RESTORE_ROLLBACK_V3"
        withCoreMaintenanceLock {
            // Exclusive creation proves this fixture owns the journal before it writes or cleans it.
            check(journal.mkdir()) { "Could not exclusively reserve the recovery journal fixture." }
            var scenario: ActivityScenario<MainActivity>? = null
            var primaryFailure: Throwable? = null
            try {
                pending.writeText(markerValue)
                assertTrue(
                    "A durable pending marker must be recognized before launching MainActivity",
                    GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)
                )
                scenario = ActivityScenario.launch(
                    Intent(context, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    )
                )
                instrumentation.waitForIdleSync()
                val device = UiDevice.getInstance(instrumentation)
                val recoveryTitle = device.wait(
                    Until.findObject(By.textContains("Восстановление было прервано")),
                    15_000
                )
                val recoveryAction = device.wait(
                    Until.findObject(By.textContains("ПРОВЕРИТЬ И ПРОДОЛЖИТЬ")),
                    15_000
                )
                assertNotNull(
                    "The actual MainActivity launch guard must show recovery title. " +
                        "Safe hierarchy: " + captureSafeWindowHierarchy(),
                    recoveryTitle
                )
                assertNotNull(
                    "The actual MainActivity launch guard must show the recovery action. " +
                        "Safe hierarchy: " + captureSafeWindowHierarchy(),
                    recoveryAction
                )
                assertTrue("The launch guard must preserve the pending journal", pending.isFile)
                assertEquals("The launch guard must not rewrite recovery evidence", markerValue, pending.readText())
            } catch (failure: Throwable) {
                primaryFailure = failure
            } finally {
                fun recordCleanupFailure(cleanupFailure: Throwable) {
                    if (primaryFailure == null) primaryFailure = cleanupFailure
                    else primaryFailure!!.addSuppressed(cleanupFailure)
                }
                try {
                    scenario?.close()
                } catch (cleanupFailure: Throwable) {
                    recordCleanupFailure(cleanupFailure)
                }
                try {
                    if (pending.exists()) check(pending.delete()) { "Could not remove the owned pending-marker fixture." }
                } catch (cleanupFailure: Throwable) {
                    recordCleanupFailure(cleanupFailure)
                }
                try {
                    if (journal.exists()) check(journal.delete()) { "Could not remove the owned recovery-journal fixture." }
                } catch (cleanupFailure: Throwable) {
                    recordCleanupFailure(cleanupFailure)
                }
            }
            primaryFailure?.let { throw it }
        }
    }

    @Test
    fun recoveryDiagnosticsFailClosedWhenCacheInspectionIsUnavailable() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedDiagnosticContext(targetContext) { diagnosticContext ->
            val unavailableCache = File.createTempFile(
                "missing-diagnostic-cache-",
                ".tmp",
                diagnosticContext.cacheDir
            )
            val failure = assertThrows(java.io.IOException::class.java) {
                recoveryPendingForDiagnostics(diagnosticContext, cacheDirectory = unavailableCache)
            }
            assertTrue(failure.message.orEmpty().contains("Could not inspect rollback recovery cache directory"))
            assertTrue("The deliberately non-directory cache fixture must remain owned by this test",
                unavailableCache.isFile)
        }
    }

}
