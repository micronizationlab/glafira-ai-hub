package com.micronizationlab.glafira

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupSettingsSmokeTest {
    @Test
    fun manualBackupActionRemainsEnabledAndExplainsMissingFolder() = withUiSmokePreferenceLock {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        requireNoPendingRecoveryForUiSmokeTest(context)
        recoverUiSmokeTestPreferences(context)
        recoverInterruptedProjectFileRestores(context.filesDir)

        val biometricPreferences = context.getSharedPreferences("glafira_prefs", android.content.Context.MODE_PRIVATE)
        val originalBiometricPresent = biometricPreferences.contains("biometric_enabled")
        val originalBiometric = biometricPreferences.getBoolean("biometric_enabled", false)
        val backupPreferences = context.getSharedPreferences(
            GlafiraBackupWorker.BACKUP_PREFS,
            android.content.Context.MODE_PRIVATE
        )
        // SharedPreferences treats a null string as an absent key; capture the value once
        // so presence and value cannot come from two different concurrent reads.
        val originalTreeUri = backupPreferences.getString(GlafiraBackupWorker.KEY_TREE_URI, null)
        persistBiometricPreferenceSnapshot(context, originalBiometricPresent, originalBiometric)
        persistBackupTreePreferenceSnapshot(context, originalTreeUri)
        var scenario: ActivityScenario<MainActivity>? = null
        var primaryFailure: Throwable? = null
        try {
            check(biometricPreferences.edit().putBoolean("biometric_enabled", false).commit()) {
                "Could not disable biometric lock for the home-screen smoke test"
            }
            check(backupPreferences.edit().remove(GlafiraBackupWorker.KEY_TREE_URI).commit()) {
                "Could not isolate backup-folder preference for the smoke test"
            }
            scenario = withRecoveryLaunchGuard(context) {
                ActivityScenario.launch<MainActivity>(
                    Intent(context, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    )
                )
            }
            val device = UiDevice.getInstance(instrumentation)
            awaitHomeScreen(device, context)
            assertTrue(
                "Settings action did not become accessible after workspace readiness",
                device.wait(Until.hasObject(By.descContains("Открыть настройки")), 10_000)
            )
            val settingsButton = device.findObject(By.descContains("Открыть настройки"))
                ?: error("Settings action disappeared after readiness wait")
            assertTrue(
                "Settings action is not visible",
                settingsButton.visibleBounds.let { it.width() > 0 && it.height() > 0 }
            )
            settingsButton.click()
            assertTrue(
                "Settings screen did not open",
                device.wait(Until.hasObject(By.text("НАСТРОЙКИ")), 10_000)
            )

            // Compose Settings is a verticalScroll Column. The heading is not a stable
            // accessibility selector on every emulator API level, so locate the actual
            // actionable semantic node while moving through the viewport in bounded steps.
            val buttonSelector = By.descContains("Создать резервную копию сейчас")
            var saveAction = device.wait(Until.findObject(buttonSelector), 500)
            repeat(16) {
                if (saveAction == null || saveAction.visibleBounds.height() < 80) {
                    device.swipe(
                        device.displayWidth / 2,
                        (device.displayHeight * 0.82f).toInt(),
                        device.displayWidth / 2,
                        (device.displayHeight * 0.28f).toInt(),
                        18
                    )
                    device.waitForIdle()
                    saveAction = device.wait(Until.findObject(buttonSelector), 500)
                }
            }
            assertNotNull("Manual backup button is not reachable in Settings", saveAction)
            val button = requireNotNull(saveAction)
            assertTrue("Manual backup button is disabled before input", button.isEnabled)
            val bounds = button.visibleBounds
            assertTrue(
                "Manual backup action does not expose a sufficiently large visible hit target: $bounds",
                bounds.width() > 0 && bounds.height() >= 80
            )
            device.click(bounds.centerX(), bounds.centerY())
            device.waitForIdle()
            val guidance = device.wait(
                Until.findObject(By.desc("Сначала выбери папку Google Drive или Яндекс Диска.")), 10_000
            )
            assertNotNull(
                "Missing-folder guidance was not shown after the manual backup action",
                guidance
            )
            assertTrue(
                "Missing-folder guidance is not visible to the owner",
                requireNotNull(guidance).visibleBounds.let { it.width() >= 80 && it.height() >= 24 }
            )
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            cleanupAndRestorePreservingFailure(
                primaryFailure,
                cleanup = { scenario?.close() },
                restore = {
                    val backupEditor = backupPreferences.edit()
                    if (originalTreeUri != null) backupEditor.putString(GlafiraBackupWorker.KEY_TREE_URI, originalTreeUri)
                    else backupEditor.remove(GlafiraBackupWorker.KEY_TREE_URI)
                    // Attempt both durable restores even if the first one fails.
                    val biometricResult = runCatching {
                        restoreBiometricPreferenceAndRelock(
                            context,
                            biometricPreferences,
                            originalBiometricPresent,
                            originalBiometric
                        )
                    }
                    // Do not let a failed biometric restore short-circuit the independent
                    // backup-destination commit.
                    val backupResult = runCatching {
                        val committed = backupEditor.commit()
                        if (committed) clearBackupTreePreferenceSnapshot(context)
                        check(committed) { "Could not restore the original backup destination." }
                    }
                    val biometricFailure = biometricResult.exceptionOrNull()
                    val backupFailure = backupResult.exceptionOrNull()
                    if (biometricFailure != null && backupFailure != null && biometricFailure !== backupFailure) {
                        biometricFailure.addSuppressed(backupFailure)
                    }
                    biometricFailure?.let { throw it }
                    backupFailure?.let { throw it }
                    biometricResult.getOrDefault(false) && backupResult.isSuccess
                }
            )
        }
    }
}
