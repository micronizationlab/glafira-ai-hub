package com.micronizationlab.glafira

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProjectSelectorSmokeTest {
    private lateinit var preferences: android.content.SharedPreferences
    private var originalBiometric = false
    private var originalBiometricPresent = false
    private var preferenceCaptured = false
    private var projectStoresCaptured = false
    private var originalProjects: List<Project> = emptyList()
    private var originalDeletedProjects: Set<String> = emptySet()
    private var originalGlafiraPreferences: Map<String, Any?> = emptyMap()

    @Before
    fun captureBiometricPreference() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        UiSmokeTestPreferenceLock.acquire()
        try {
            // Recover a previously persisted biometric snapshot before capturing the real
            // preference state for this test. No Activity is launched from this setup hook.
            resetRecoveryJournalForUiSmokeTest(context)
            preferences = context.getSharedPreferences("glafira_prefs", android.content.Context.MODE_PRIVATE)
            recoverInterruptedBiometricPreference(context, preferences)
            originalProjects = loadProjects(context)
            originalDeletedProjects = deletedProjectStore(context.filesDir).read { emptySet() }
            originalGlafiraPreferences = preferences.all.mapValues { (_, value) ->
                if (value is Set<*>) value.toSet() else value
            }
            projectStoresCaptured = true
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
        } finally {
            try {
                if (projectStoresCaptured) {
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                    saveProjects(context, originalProjects)
                    deletedProjectStore(context.filesDir).write(originalDeletedProjects)
                    val editor = preferences.edit().clear()
                    originalGlafiraPreferences.forEach { (key, value) ->
                        when (value) {
                            is String -> editor.putString(key, value)
                            is Boolean -> editor.putBoolean(key, value)
                            is Int -> editor.putInt(key, value)
                            is Long -> editor.putLong(key, value)
                            is Float -> editor.putFloat(key, value)
                            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                            null -> editor.remove(key)
                            else -> error("Unsupported SharedPreferences value for $key")
                        }
                    }
                    check(editor.commit()) { "Could not restore the original project preferences after UI smoke test." }
                }
            } finally {
                projectStoresCaptured = false
                preferenceCaptured = false
                UiSmokeTestPreferenceLock.release()
            }
        }
    }
    @Test
    fun homeProjectPickerShowsReadableNamesAndSwitchesBuiltInWorkspaces() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Reject orphaned recovery replacement temps before mutating project or preference fixtures.
        assertNoRestoreReplacementTempsForUiLaunch(context)
        deletedProjectStore(context.filesDir).write(emptySet())
        saveProjects(context, defaultProjects())
        assertTrue(
            "VodorodAktiv must be present in the seeded project store",
            loadProjects(context).any { it.id == "vodorodaktiv" && it.name == "ВодородАктив" }
        )
        assertTrue(
            "Could not disable biometric lock for project selector acceptance",
            context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("biometric_enabled", false).commit()
        )

        val device = UiDevice.getInstance(instrumentation)
        val personalSelector = By.desc("Выбрать проект: Личное")
        withRecoveryLaunchGuard(context) {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            )
            awaitHomeScreen(device, context)
        }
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
    }
}
