package com.micronizationlab.glafira

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ProjectSelectorSmokeTest {
    @Test
    fun homeProjectPickerShowsReadableNamesAndSwitchesBuiltInWorkspaces() = withUiSmokePreferenceLock {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        requireNoPendingRecoveryForUiSmokeTest(context)
        recoverUiSmokeTestPreferences(context)
        recoverInterruptedProjectFileRestores(context.filesDir)

        val biometricPreferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val originalBiometricPresent = biometricPreferences.contains("biometric_enabled")
        val originalBiometric = biometricPreferences.getBoolean("biometric_enabled", false)
        persistBiometricPreferenceSnapshot(context, originalBiometricPresent, originalBiometric)
        val managedProjectFiles = requireNotNull(context.filesDir.listFiles()) {
            "Could not snapshot the existing project files before seeding the smoke-test workspace."
        }.filter { file ->
            file.name == "projects.json" || file.name.startsWith("projects.json.") ||
                file.name == "deleted_projects.json" || file.name.startsWith("deleted_projects.json.") ||
                file.name == "storage_diagnostics.log"
        }
        val originalProjectFiles = managedProjectFiles.associate { it.name to it.readBytes() }
        // Publish every original file and the absence manifest before seeding any test data.
        stageProjectFileRestores(context.filesDir, originalProjectFiles)
        var scenario: ActivityScenario<MainActivity>? = null
        var primaryFailure: Throwable? = null
        try {
            deletedProjectStore(context.filesDir).write(emptySet())
            saveProjects(context, defaultProjects())
            assertTrue(
                "VodorodAktiv must be present in the seeded project store",
                loadProjects(context).any { it.id == "vodorodaktiv" && it.name == "ВодородАктив" }
            )
            check(biometricPreferences.edit().putBoolean("biometric_enabled", false).commit()) {
                "Could not disable biometric lock for project selector acceptance"
            }

            scenario = withRecoveryLaunchGuard(context) {
                ActivityScenario.launch<MainActivity>(
                    Intent(context, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    )
                )
            }
            val device = UiDevice.getInstance(instrumentation)
            val personalSelector = By.desc("Выбрать проект: Личное")
            awaitHomeScreen(device, context)
            assertTrue(
                "Home screen did not expose the active Personal project selector",
                device.wait(Until.hasObject(personalSelector), 10_000)
            )
            val selector = device.findObject(personalSelector)
            assertTrue("Home project selector is not clickable", selector.isClickable)
            selector.click()

            val vodorodaktiv = By.text("ВодородАктив")
            assertTrue(
                "Built-in VodorodAktiv project is missing or unreadable in the picker",
                device.wait(Until.hasObject(vodorodaktiv), 5_000)
            )
            device.findObject(vodorodaktiv).click()
            val selectedBusiness = By.desc("Выбрать проект: ВодородАктив")
            assertTrue(
                "Selecting VodorodAktiv did not switch the active workspace",
                device.wait(Until.hasObject(selectedBusiness), 5_000)
            )

            device.findObject(selectedBusiness).click()
            val token = By.text("Токен")
            assertTrue("Built-in Token project is missing or unreadable", device.wait(Until.hasObject(token), 5_000))
            device.findObject(token).click()
            assertTrue(
                "Selecting Token did not update the active workspace",
                device.wait(Until.hasObject(By.desc("Выбрать проект: Токен")), 5_000)
            )
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            cleanupAndRestorePreservingFailure(
                primaryFailure,
                cleanup = { scenario?.close() },
                restore = {
                    var fileRestoreFailure: Throwable? = null
                    val filesRestored = runCatching {
                        val currentManagedFiles = requireNotNull(context.filesDir.listFiles()) {
                            "Could not enumerate project files during smoke-test cleanup."
                        }.filter { file ->
                        file.name == "projects.json" || file.name.startsWith("projects.json.") ||
                            file.name == "deleted_projects.json" || file.name.startsWith("deleted_projects.json.") ||
                            file.name == "storage_diagnostics.log"
                    }
                    var restored = true
                    currentManagedFiles.filterNot { it.name in originalProjectFiles }.forEach {
                        if (it.exists() && !it.delete()) restored = false
                    }
                        originalProjectFiles.forEach { (name, bytes) ->
                            restoreProjectFileAtomically(context.filesDir, name, bytes)
                        }
                        completeProjectFileRestores(context.filesDir)
                        restored
                    }.onFailure { fileRestoreFailure = it }.getOrDefault(false)
                    // Restore the security preference even if project-file enumeration or
                    // cleanup failed; never short-circuit the independent restoration.
                    val biometricRestoreFailure = runCatching {
                        restoreBiometricPreferenceAndRelock(
                            context,
                            biometricPreferences,
                            originalBiometricPresent,
                            originalBiometric
                        )
                    }.exceptionOrNull()
                    if (fileRestoreFailure != null) {
                        if (biometricRestoreFailure != null && fileRestoreFailure !== biometricRestoreFailure) {
                            fileRestoreFailure.addSuppressed(biometricRestoreFailure)
                        }
                        throw fileRestoreFailure
                    }
                    if (biometricRestoreFailure != null) throw biometricRestoreFailure
                    filesRestored
                }
            )
        }
    }
}
