package com.micronizationlab.glafira

import android.content.Context
import android.content.ContextWrapper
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {

    private var originalBiometricPresent = false
    private var originalBiometric = false
    private var biometricSnapshotCaptured = false
    private var preferenceLockAcquired = false
    private lateinit var biometricPreferences: android.content.SharedPreferences
    private var activeScenario: ActivityScenario<MainActivity>? = null

    @Before
    fun captureBiometricPreference() {
        UiSmokeTestPreferenceLock.acquire()
        preferenceLockAcquired = true
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Recover a snapshot left by a process-killed prior run before capturing a new one.
        recoverInterruptedBiometricPreference(context)
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val capturedPresence = preferences.contains("biometric_enabled")
        val capturedValue = preferences.getBoolean("biometric_enabled", false)
        // Persist before any mutation; only publish the in-memory snapshot after the
        // durable write succeeds. @After is not guaranteed after process death.
        persistBiometricPreferenceSnapshot(context, capturedPresence, capturedValue)
        biometricPreferences = preferences
        originalBiometricPresent = capturedPresence
        originalBiometric = capturedValue
        biometricSnapshotCaptured = true
    }

    @After
    fun restoreBiometricPreference() {
        val scenarioCloseFailure = runCatching { activeScenario?.close() }.exceptionOrNull()
        activeScenario = null
        try {
            if (biometricSnapshotCaptured) {
                restorePreferencePreservingFailure(scenarioCloseFailure) {
                    val editor = biometricPreferences.edit()
                    if (originalBiometricPresent) editor.putBoolean("biometric_enabled", originalBiometric)
                    else editor.remove("biometric_enabled")
                    val committed = editor.commit()
                    if (committed) clearBiometricPreferenceSnapshot(
                        InstrumentationRegistry.getInstrumentation().targetContext
                    )
                    committed
                }
            }
            // Do not swallow ActivityScenario.close() failures after restoring state.
            scenarioCloseFailure?.let { throw it }
        } finally {
            if (preferenceLockAcquired) {
                UiSmokeTestPreferenceLock.release()
                preferenceLockAcquired = false
            }
        }
    }

    private class IsolatedSmokeContext(base: Context, root: File) : ContextWrapper(base) {
        private val files = File(root, "files").apply { check(mkdirs()) }
        private val noBackup = File(root, "no-backup").apply { check(mkdirs()) }
        private val cache = File(root, "cache").apply { check(mkdirs()) }
        override fun getApplicationContext(): Context? = this
        override fun getFilesDir(): File = files
        override fun getNoBackupFilesDir(): File = noBackup
        override fun getCacheDir(): File = cache
    }

    private inline fun <T> withIsolatedSmokeContext(base: Context, block: (Context) -> T): T {
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "ui-smoke-diagnostic-").toFile()
        var primaryFailure: Throwable? = null
        try {
            return block(IsolatedSmokeContext(base, root))
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try {
                if (root.exists()) check(root.deleteRecursively()) {
                    "Could not remove the exclusively owned UI smoke diagnostic fixture."
                }
            } catch (cleanupFailure: Throwable) {
                if (primaryFailure != null) {
                    if (primaryFailure !== cleanupFailure) primaryFailure!!.addSuppressed(cleanupFailure)
                } else throw cleanupFailure
            }
        }
    }

    private fun <T> withBiometricPreference(
        context: Context,
        value: Boolean,
        cleanup: () -> Unit = {},
        block: () -> T
    ): T {
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val originalPresent = preferences.contains("biometric_enabled")
        val originalValue = preferences.getBoolean("biometric_enabled", false)
        var primaryFailure: Throwable? = null
        try {
            // Include the initial mutation inside the rollback scope: even a failed
            // commit must attempt to restore the exact original presence and value.
            check(preferences.edit().putBoolean("biometric_enabled", value).commit())
            return block()
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            cleanupAndRestorePreservingFailure(primaryFailure, cleanup) {
                val editor = preferences.edit()
                if (originalPresent) editor.putBoolean("biometric_enabled", originalValue)
                else editor.remove("biometric_enabled")
                editor.commit()
            }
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

    private fun prepareUnlockedHome(context: Context) {
        check(!recoveryPendingForDiagnostics(context)) {
            "Refusing to launch the UI smoke test while interrupted restore evidence is present."
        }
        assertTrue(
            "Could not disable biometric lock for the home-screen smoke test",
            context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("biometric_enabled", false).commit()
        )
    }

    private fun launch(): UiDevice {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val intent = Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        )
        withRecoveryLaunchGuard(context) {
            prepareUnlockedHome(context)
            activeScenario?.close()
            activeScenario = ActivityScenario.launch<MainActivity>(intent)
        }
        return UiDevice.getInstance(instrumentation).also {
            awaitHomeScreen(it, context)
        }
    }

    @Test
    fun smokePreparationRefusesPendingRestoreWithoutDeletingItsJournal() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withBiometricPreference(targetContext, true) {
            withIsolatedSmokeContext(targetContext) { diagnosticContext ->
                val journal = File(diagnosticContext.noBackupFilesDir, "glafira-restore-journal")
                assertTrue(journal.mkdir())
                val marker = File(journal, "restore.pending")
                marker.writeText("GLAFIRA_RESTORE_ROLLBACK_V3")
                val failure = assertThrows(IllegalStateException::class.java) {
                    prepareUnlockedHome(diagnosticContext)
                }
                assertTrue(failure.message.orEmpty().contains("interrupted restore evidence"))
                assertTrue("Smoke preparation must not delete the recovery journal", marker.isFile)
                assertTrue("Smoke preparation must not rewrite the recovery marker",
                    marker.readText() == "GLAFIRA_RESTORE_ROLLBACK_V3")
                assertTrue("Refused launch must not disable biometrics",
                    targetContext.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
                        .getBoolean("biometric_enabled", false))
            }
        }
    }

    @Test
    fun homeScreenWaitFailureStillCollectsStartupDiagnostics() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        withBiometricPreference(targetContext, false) {
            withIsolatedSmokeContext(targetContext) { diagnosticContext ->
                val device = UiDevice.getInstance(instrumentation)
                val injectedFailure = IllegalStateException("injected accessibility wait failure")
                val failure = assertThrows(IllegalStateException::class.java) {
                    awaitHomeScreen(device, diagnosticContext, waitForWorkspace = {
                        throw injectedFailure
                    })
                }
                assertSame(injectedFailure, failure.cause)
                assertTrue(failure.message.orEmpty().contains("recovery=false"))
                assertTrue(failure.message.orEmpty().contains("biometric=false"))
                assertTrue(failure.message.orEmpty().contains("injected accessibility wait failure"))
            }
        }
    }

    @Test
    fun idleWaitFailureIsReportedAndAccessibilityFailureRemainsCause() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        withBiometricPreference(targetContext, false) {
            withIsolatedSmokeContext(targetContext) { diagnosticContext ->
                val device = UiDevice.getInstance(instrumentation)
                val idleFailure = IllegalStateException("injected idle timeout")
                val accessibilityFailure = IllegalArgumentException("injected accessibility failure")

                val failure = assertThrows(IllegalStateException::class.java) {
                    awaitHomeScreen(
                        device = device,
                        context = diagnosticContext,
                        waitForIdle = { throw idleFailure },
                        waitForWorkspace = { throw accessibilityFailure }
                    )
                }

                assertSame(accessibilityFailure, failure.cause)
                assertTrue(failure.message.orEmpty().contains("idle=error: IllegalStateException: injected idle timeout"))
                assertTrue(failure.message.orEmpty().contains("accessibility=error: IllegalArgumentException"))
            }
        }
    }

    @Test
    fun preferenceRestoreFailureIsSuppressedInsteadOfReplacingPrimaryFailure() {
        val primaryFailure = IllegalStateException("original smoke-test failure")

        restorePreferencePreservingFailure(primaryFailure) { false }

        assertTrue(primaryFailure.suppressed.single().message.orEmpty().contains("Could not restore preference"))
    }

    @Test
    fun fixtureCleanupFailureStillRestoresBiometricPreference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val originalPresent = preferences.contains("biometric_enabled")
        val originalValue = preferences.getBoolean("biometric_enabled", false)
        val changedValue = !originalValue
        val primaryFailure = IllegalStateException("original diagnostic assertion failure")

        val observed = assertThrows(IllegalStateException::class.java) {
            withBiometricPreference(
                context = context,
                value = changedValue,
                cleanup = { error("injected fixture cleanup failure") }
            ) {
                throw primaryFailure
            }
        }
        assertSame("The fixture must preserve the original diagnostic failure", primaryFailure, observed)
        assertTrue(
            "Cleanup failure must remain attached to the original diagnostic failure",
            primaryFailure.suppressed.any {
                it.message.orEmpty().contains("injected fixture cleanup failure")
            }
        )
        assertEquals("The actual biometric value must be restored despite cleanup failure",
            originalValue, preferences.getBoolean("biometric_enabled", false))
        assertEquals("The original preference presence must be restored",
            originalPresent, preferences.contains("biometric_enabled"))
    }

    @Test
    fun hierarchySummaryPreservesRepresentativeHeadTailAndRespectsLimit() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(targetContext) { diagnosticContext ->
            val file = File(diagnosticContext.cacheDir, "bounded-hierarchy.xml")
            val headNode = "<node id=\"startup-gate\" text=\"Recovery blocked\"/>"
            val tailNode = "<node id=\"active-screen\" text=\"Recovery screen\"/>"
            file.writeText(headNode + "x".repeat(12_100) + tailNode, Charsets.UTF_8)
            val summary = readRedactedBoundedWindowHierarchy(file)
            assertTrue("The retained prefix must preserve the first node ID",
                summary.contains("id=\"startup-gate\""))
            assertTrue("The retained tail must preserve the final node ID",
                summary.contains("id=\"active-screen\""))
            assertFalse("Visible text in the prefix must be redacted", summary.contains("Recovery blocked"))
            assertFalse("Visible text in the tail must be redacted", summary.contains("Recovery screen"))
            assertTrue(summary.contains("[REDACTED]"))
            assertTrue(summary.contains("middle omitted"))
            assertTrue(summary.length <= 12_000)
        }
    }

    @Test
    fun startupDiagnosticsRetainGatesWhenWindowHierarchyCannotBeWritten() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        withBiometricPreference(targetContext, true) {
            withIsolatedSmokeContext(targetContext) { diagnosticContext ->
                val parentFile = File.createTempFile(
                    "ui-smoke-hierarchy-parent-",
                    ".tmp",
                    diagnosticContext.cacheDir
                )
                val impossibleHierarchy = File(parentFile, "window.xml")
                val diagnostics = collectHomeScreenDiagnostics(
                    UiDevice.getInstance(instrumentation),
                    diagnosticContext,
                    impossibleHierarchy
                )
                assertTrue("Recovery gate must be false in the isolated fixture: $diagnostics",
                    diagnostics.contains("recovery=false"))
                assertTrue("Biometric gate must reflect the enabled fixture: $diagnostics",
                    diagnostics.contains("biometric=true"))
                assertTrue(diagnostics.contains("wait=not recorded"))
                assertTrue(diagnostics.contains("hierarchyPath="))
                assertTrue(diagnostics.contains("dump failed:") || diagnostics.contains("read failed:"))
                assertTrue("The non-directory parent must remain an exclusively owned fixture",
                    parentFile.isFile)
            }
        }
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
    fun redactedHierarchyHandlesWhitespaceAndUsesFullCharacterBudget() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(targetContext) { diagnosticContext ->
            val file = File(diagnosticContext.cacheDir, "hierarchy-redaction.xml")
            file.writeText("<node text = \"Пароль: secret-value\" content-desc = \"private@example.test\" />")
            val redacted = readRedactedBoundedWindowHierarchy(file, maximumCharacters = 4096)
            assertTrue(redacted.contains("text = \"[REDACTED]\""))
            assertTrue(redacted.contains("content-desc = \"[REDACTED]\""))
            assertTrue(!redacted.contains("secret-value"))
            assertTrue(!redacted.contains("private@example.test"))

            val shortInput = "x".repeat(120)
            file.writeText(shortInput)
            assertTrue(readRedactedBoundedWindowHierarchy(file, maximumCharacters = 128) == shortInput)

            file.writeText("y".repeat(300))
            val truncated = readRedactedBoundedWindowHierarchy(file, maximumCharacters = 128)
            assertTrue(truncated.length == 128)
            assertTrue(truncated.contains("middle omitted"))
        }
    }

    @Test
    fun successfulDiagnosticsRedactHierarchyAndDeleteCaptureFile() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(targetContext) { diagnosticContext ->
            val captureFile = File(diagnosticContext.cacheDir, "successful-hierarchy-capture.xml")
            val diagnostics = collectHomeScreenDiagnostics(
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),
                diagnosticContext,
                captureFile,
                dumpHierarchy = { file ->
                    file.writeText(
                        "<hierarchy><node text=\"secret-value\" content-desc=\"private@example.test\"/></hierarchy>",
                        Charsets.UTF_8
                    )
                }
            )
            assertTrue("Successful capture must redact text attributes",
                diagnostics.contains("text=\"[REDACTED]\""))
            assertTrue("Successful capture must redact content descriptions",
                diagnostics.contains("content-desc=\"[REDACTED]\""))
            assertFalse("Raw text secret must not reach diagnostics", diagnostics.contains("secret-value"))
            assertFalse("Raw description secret must not reach diagnostics", diagnostics.contains("private@example.test"))
            assertTrue("Successful capture must report cleanup completion",
                diagnostics.contains("cleanup=complete"))
            assertFalse("The successful capture file must be removed", captureFile.exists())
        }
    }

    @Test
    fun workspaceWaitFailurePreservesIdleAndDiagnosticsExceptions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val idleFailure = IllegalStateException("idle wait failed")
        val workspaceFailure = IllegalArgumentException("workspace wait failed")
        val diagnosticsFailure = IOException("diagnostics capture failed")
        val failure = assertThrows(IllegalStateException::class.java) {
            awaitHomeScreen(
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()),
                context,
                timeoutMillis = 1,
                waitForIdle = { throw idleFailure },
                waitForWorkspace = { throw workspaceFailure },
                collectDiagnostics = { _, _ -> throw diagnosticsFailure }
            )
        }
        assertSame("The workspace exception remains the primary cause", workspaceFailure, failure.cause)
        assertTrue("The idle wait stack remains attached", failure.suppressed.any { it === idleFailure })
        assertTrue("A diagnostics exception must not replace the wait failure",
            failure.suppressed.any { it === diagnosticsFailure })
    }

    @Test
    fun legacyBiometricRecoveryWinsOverNewSnapshotCapturedFromTemporaryValue() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val legacy = context.getSharedPreferences("glafira_ui_smoke_recovery", Context.MODE_PRIVATE)
        check(legacy.edit()
            .putBoolean("pending", true)
            .putBoolean("original_biometric_present", true)
            .putBoolean("original_biometric", true)
            .commit())
        check(biometricPreferences.edit().putBoolean("biometric_enabled", false).commit())
        // Simulate a newer snapshot captured before the legacy record was migrated.
        persistBiometricPreferenceSnapshot(context, present = true, value = false)

        recoverInterruptedBiometricPreference(context)

        assertTrue("The legacy original value must win over a newer snapshot of the temporary disabled state",
            biometricPreferences.getBoolean("biometric_enabled", false))
        assertFalse("Legacy recovery record must clear only after the preference commit",
            legacy.getBoolean("pending", false))
        assertFalse("Superseded temporary snapshot must be cleared after legacy recovery",
            File(context.noBackupFilesDir, "android-ui-smoke-biometric.snapshot").exists())
    }

    @Test
    fun recoveryDiagnosticUsesSuppliedContextWhenApplicationContextIsNull() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolatedContext ->
            val rollback = File(isolatedContext.cacheDir, "glafira-rollback-recovery-null-context.tmp")
            rollback.writeText("rollback evidence must remain unchanged")
            val context = object : ContextWrapper(isolatedContext) {
                override fun getApplicationContext(): Context? = null
            }
            assertTrue(
                "A matching rollback temp in the supplied context must report pending recovery",
                recoveryPendingForDiagnostics(context)
            )
            assertTrue("The diagnostic read must not delete the rollback temp", rollback.isFile)
            assertTrue(
                "The diagnostic read must not rewrite the rollback temp",
                rollback.readText() == "rollback evidence must remain unchanged"
            )
        }
    }

    @Test
    fun partialRecoveryJournalIsPendingBeforeEitherMarkerIsPublished() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolated ->
            val journal = File(isolated.noBackupFilesDir, "glafira-restore-journal")
            assertTrue(journal.mkdir())
            val partial = File(journal, "rollback-key-alias.tmp")
            partial.writeText("partial ownership metadata")
            assertTrue("A partially written journal must block smoke launch",
                recoveryPendingForDiagnostics(isolated))
            assertEquals("Diagnostics must not mutate partial recovery evidence",
                "partial ownership metadata", partial.readText())
        }
    }

    @Test
    fun hierarchyReaderBoundsVeryLongAttributeNames() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolated ->
            val file = File(isolated.cacheDir, "long-attribute-name.xml")
            file.writeText("<node " + "x".repeat(1_000_000) + "=\"ignored\" text=\"secret-value\"/>")
            val result = readRedactedBoundedWindowHierarchy(file, maximumCharacters = 256)
            assertTrue("Retained diagnostics must remain within the configured cap", result.length <= 256)
            assertFalse("Sensitive text following an oversized name must still be redacted",
                result.contains("secret-value"))
        }
    }

    @Test
    fun hierarchyCleanupReportsOverwriteFailureAfterAttemptingDeletion() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolated ->
            val file = File(isolated.cacheDir, "overwrite-failure.xml").apply { writeText("sensitive") }
            val failure = assertThrows(IOException::class.java) {
                eraseAndDelete(file) { throw IOException("injected overwrite failure") }
            }
            assertTrue(failure.message.orEmpty().contains("overwrite failed"))
            assertTrue(failure.cause?.message.orEmpty().contains("injected overwrite failure"))
            assertFalse("Deletion must still be attempted after overwrite failure", file.exists())
        }
    }

    @Test
    fun identicalCleanupAndRestoreFailuresDoNotSelfSuppressOrSkipRestore() {
        val primary = IllegalStateException("same failure instance")
        var restored = false
        cleanupAndRestorePreservingFailure(
            primaryFailure = primary,
            cleanup = { throw primary },
            restore = { restored = true; true }
        )
        assertTrue("Preference restoration must still run after same-instance cleanup failure", restored)
        assertTrue("Self-suppression must not replace the original failure", primary.suppressed.isEmpty())

        val restorePrimary = IllegalStateException("same restore failure instance")
        restorePreferencePreservingFailure(restorePrimary) { throw restorePrimary }
        assertTrue("Restore self-suppression must be skipped", restorePrimary.suppressed.isEmpty())
    }

    @Test
    fun interruptedBiometricSnapshotIsRecoveredBeforeNextSmokeRun() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val originalPresent = preferences.contains("biometric_enabled")
        val originalValue = preferences.getBoolean("biometric_enabled", false)
        persistBiometricPreferenceSnapshot(context, originalPresent, originalValue)
        assertTrue(preferences.edit().putBoolean("biometric_enabled", !originalValue).commit())

        recoverInterruptedBiometricPreference(context)

        assertEquals(originalPresent, preferences.contains("biometric_enabled"))
        assertEquals(originalValue, preferences.getBoolean("biometric_enabled", false))
    }

    @Test
    fun validEmptyRestoreTempRegistryAllowsLaunchGuardAndRemainsUnchanged() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolated ->
            val registry = File(isolated.noBackupFilesDir, ".glafira-restore-temp-registry.json")
            val cleanRegistry = """{"format":1,"paths":[]}""".toByteArray(Charsets.UTF_8)
            registry.writeBytes(cleanRegistry)
            assertFalse(
                "A valid empty registry is the durable clean-state sentinel",
                recoveryPendingForDiagnostics(isolated)
            )
            withRecoveryLaunchGuard(isolated) {
                assertTrue(
                    "The launch guard must preserve the valid empty registry byte-for-byte",
                    cleanRegistry.contentEquals(registry.readBytes())
                )
            }
        }
    }

    @Test
    fun nonRegularRestoreTempRegistryIsReportedInsteadOfTreatedAsAbsent() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolated ->
            val registryDirectory = File(isolated.cacheDir, "restore-registry-directory-${System.nanoTime()}")
            assertTrue(registryDirectory.mkdir())
            try {
                val failure = assertThrows(IOException::class.java) {
                    recoveryPendingForDiagnostics(isolated, registryFile = registryDirectory)
                }
                assertTrue(
                    "A present non-regular registry must be reported as unsafe, not as absent",
                    failure.message.orEmpty().contains("небезопасен")
                )
            } finally {
                assertTrue(registryDirectory.delete())
            }
        }
    }

    @Test
    fun oversizedRestoreTempRegistryIsBoundedAndPreservedAsRecoveryEvidence() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        withIsolatedSmokeContext(target) { isolated ->
            val registry = File(isolated.cacheDir, "oversized-restore-registry-${System.nanoTime()}.json")
            val oversized = ByteArray(1024 * 1024 + 1) { 'x'.code.toByte() }
            registry.writeBytes(oversized)
            try {
                val failure = assertThrows(IOException::class.java) {
                    recoveryPendingForDiagnostics(isolated, registryFile = registry)
                }
                assertTrue(
                    "Oversized registry diagnostics must identify the size bound",
                    failure.message.orEmpty().contains("превышает допустимый размер")
                )
                assertEquals("Oversized registry bytes must remain untouched", oversized.size.toLong(), registry.length())
                assertTrue("Oversized registry content must be preserved", oversized.contentEquals(registry.readBytes()))
            } finally {
                assertTrue(registry.delete())
            }
        }
    }

    @Test
    fun mainActivityLaunchesAndRemainsForegrounded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        prepareUnlockedHome(context)
        val scenario = ActivityScenario.launch<MainActivity>(
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            )
        )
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
}
