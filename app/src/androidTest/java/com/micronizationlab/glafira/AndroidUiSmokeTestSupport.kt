package com.micronizationlab.glafira

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.io.IOException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.runBlocking

internal object UiSmokeTestPreferenceLock {
    private val lock = java.util.concurrent.locks.ReentrantLock(true)
    fun acquire() = lock.lock()
    fun release() = lock.unlock()
}

internal fun <T> withCoreMaintenanceLock(block: () -> T): T =
    runBlocking { GlafiraCoreMaintenanceGate.withExclusive { block() } }

internal fun <T> withCoreMaintenanceReadOnlyLock(block: () -> T): T =
    runBlocking { GlafiraCoreMaintenanceGate.withExclusiveReadOnly { block() } }

internal fun <T> withRecoveryLaunchGuard(context: Context, block: () -> T): T =
    withCoreMaintenanceReadOnlyLock {
        resetRecoveryJournalForUiSmokeTest(context)
        assertNoRestoreReplacementTempsForUiLaunch(context)
        block()
    }

internal fun assertNoRestoreReplacementTempsForUiLaunch(context: Context) {
    val filesDirectory = context.applicationContext.filesDir.toPath()
    val found = Files.walk(filesDirectory).use { paths ->
        paths.anyMatch { path ->
            path.fileName?.toString()?.endsWith(".restore-tmp") == true &&
                pathExistsNoFollowOrThrow(path)
        }
    }
    check(!found) { "Unexpected restore replacement temp; UI smoke-test launch is blocked." }
}

private fun pathExistsNoFollowOrThrow(path: Path): Boolean = try {
    Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    true
} catch (_: NoSuchFileException) {
    false
} catch (error: Exception) {
    throw IOException("Could not inspect recovery artifact: $path", error)
}

internal fun resetRecoveryJournalForUiSmokeTest(context: Context) {
    val app = context.applicationContext
    val journal = File(app.noBackupFilesDir, "glafira-restore-journal")
    val snapshot = File(app.filesDir, ".glafira-core-snapshot")
    val registry = File(app.noBackupFilesDir, ".glafira-restore-temp-registry.json")
    val cleanupPending = File(app.noBackupFilesDir, ".glafira-restore-cleanup.pending")
    check(!pathExistsNoFollowOrThrow(cleanupPending.toPath())) {
        "Unexpected markerless cleanup indicator; UI smoke-test setup will not delete recovery evidence."
    }
    check(!pathExistsNoFollowOrThrow(journal.toPath())) {
        "Unexpected recovery journal; UI smoke-test setup will not delete recovery evidence."
    }
    check(!pathExistsNoFollowOrThrow(snapshot.toPath())) {
        "Unexpected plaintext snapshot; UI smoke-test setup will not delete recovery evidence."
    }
    // A valid empty registry is the durable clean-state sentinel written by BackupArchive.
    // Preserve it; only a non-empty or malformed registry is recovery evidence that blocks setup.
    if (pathExistsNoFollowOrThrow(registry.toPath())) {
        check(!Files.isSymbolicLink(registry.toPath()) &&
            Files.isRegularFile(registry.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) { "Unsafe restore-temp registry; UI smoke-test setup will not delete recovery evidence." }
        val paths = try {
            BackupArchive.readRestoreTempRegistryForDiagnostics(registry)
        } catch (error: Exception) {
            throw IllegalStateException(
                "Unreadable restore-temp registry; UI smoke-test setup will not delete recovery evidence.",
                error
            )
        }
        check(paths.isEmpty()) {
            "Non-empty restore-temp registry; UI smoke-test setup will not delete recovery evidence."
        }
    }
    val stale = app.cacheDir.listFiles { file ->
        (file.name.startsWith("glafira-rollback-recovery-") ||
            file.name.startsWith("glafira-committed-rollback-verify-") ||
            file.name.startsWith("glafira-uncommitted-rollback-verify-")) && file.name.endsWith(".tmp")
    }
    check(stale != null && stale.none { pathExistsNoFollowOrThrow(it.toPath()) }) {
        "Unexpected decrypted rollback temp; UI smoke-test setup will not delete it."
    }
}

/** Preference file holding the original biometric value until restoration and task shutdown are confirmed. */
private const val UI_SMOKE_RECOVERY_PREFS = "glafira_ui_smoke_recovery"

internal fun recoverInterruptedBiometricPreference(
    context: Context,
    preferences: android.content.SharedPreferences,
    recoveryStoreName: String = UI_SMOKE_RECOVERY_PREFS
) {
    val state = context.getSharedPreferences(recoveryStoreName, Context.MODE_PRIVATE)
    if (!state.getBoolean("pending", false)) return
    val original = state.getBoolean("original_biometric", false)
    // Older recovery snapshots predate the presence bit and always captured a value.
    val originalPresent = state.getBoolean("original_biometric_present", true)
    restoreBiometricPreferenceAndRelock(
        context, preferences, original, originalPresent, recoveryStoreName = recoveryStoreName
    )
}

internal fun persistOriginalBiometricPreference(
    context: Context,
    originalBiometric: Boolean,
    originalBiometricPresent: Boolean = true,
    recoveryStoreName: String = UI_SMOKE_RECOVERY_PREFS
) {
    check(context.getSharedPreferences(recoveryStoreName, Context.MODE_PRIVATE)
        .edit()
        .putBoolean("original_biometric", originalBiometric)
        .putBoolean("original_biometric_present", originalBiometricPresent)
        .putBoolean("pending", true)
        .commit()) {
        "Could not persist the original biometric preference before UI smoke-test mutation."
    }
}

/** Restore persisted state and always invalidate the prior MainActivity task, even on failure. */
private fun activeUiSmokeActivities(): Set<Activity> {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var activities: Set<Activity> = emptySet()
    instrumentation.runOnMainSync {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        activities = listOf(
            Stage.PRE_ON_CREATE,
            Stage.CREATED,
            Stage.STARTED,
            Stage.RESUMED,
            Stage.PAUSED,
            Stage.STOPPED,
            Stage.RESTARTED
        ).flatMap { monitor.getActivitiesInStage(it) }.toSet()
    }
    return activities
}

private fun awaitUiSmokeActivitiesDestroyed(activities: Set<Activity>) {
    if (activities.isEmpty()) return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val deadline = SystemClock.uptimeMillis() + 5_000L
    while (true) {
        var anyAlive = false
        instrumentation.runOnMainSync {
            anyAlive = activities.any { !it.isDestroyed }
        }
        if (!anyAlive) return
        check(SystemClock.uptimeMillis() < deadline) {
            "The previous UI smoke-test Activity did not reach destruction before its recovery snapshot was cleared."
        }
        SystemClock.sleep(50L)
    }
}

internal fun restoreBiometricPreferenceAndRelock(
    context: Context,
    preferences: android.content.SharedPreferences,
    originalBiometric: Boolean,
    originalBiometricPresent: Boolean = true,
    recoveryStoreName: String = UI_SMOKE_RECOVERY_PREFS,
    forceStop: () -> Unit = {
        // Do not shell out to "am force-stop" from instrumentation: the target app
        // and test runner share the instrumented process, so force-stop kills the runner.
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        activityManager.appTasks.forEach { task -> task.finishAndRemoveTask() }
    },
    awaitShutdown: (Set<Activity>) -> Unit = ::awaitUiSmokeActivitiesDestroyed
) {
    var failure: Throwable? = null
    var preferenceRestored = false
    try {
        val editor = preferences.edit()
        if (originalBiometricPresent) {
            editor.putBoolean("biometric_enabled", originalBiometric)
        } else {
            editor.remove("biometric_enabled")
        }
        check(editor.commit()) {
            "Could not restore biometric preference after UI smoke test"
        }
        preferenceRestored = true
    } catch (error: Throwable) {
        failure = error
    } finally {
        try {
            // A task-removal request is not proof that the previous Activity has finished.
            // Keep the durable snapshot until every pre-existing Activity is destroyed.
            val activities = activeUiSmokeActivities()
            forceStop()
            awaitShutdown(activities)
        } catch (forceStopFailure: Throwable) {
            if (failure == null) failure = forceStopFailure else failure!!.addSuppressed(forceStopFailure)
        }
    }
    if (failure != null) throw failure!!
    check(context.getSharedPreferences(recoveryStoreName, Context.MODE_PRIVATE)
        .edit().clear().commit()) {
        "Could not clear the persisted UI smoke-test recovery snapshot."
    }
}

/** Read recovery indicators without deleting a temp file that an active recovery may own. */
internal fun recoveryPendingForDiagnostics(
    context: Context,
    journalDirectory: File = File(context.applicationContext.noBackupFilesDir, "glafira-restore-journal"),
    snapshotDirectory: File = File(context.applicationContext.filesDir, ".glafira-core-snapshot"),
    registryFile: File = File(context.applicationContext.noBackupFilesDir, ".glafira-restore-temp-registry.json"),
    cleanupMarkerFile: File = File(context.applicationContext.noBackupFilesDir, ".glafira-restore-cleanup.pending"),
    filesDirectory: File = context.applicationContext.filesDir,
    cacheDirectory: File = context.applicationContext.cacheDir
): Boolean {
    val markers = listOf(
        File(journalDirectory, "restore.pending"),
        File(journalDirectory, "restore.committed"),
        cleanupMarkerFile,
        snapshotDirectory
    )
    if (pathExistsNoFollowOrThrow(journalDirectory.toPath()) ||
        markers.any { pathExistsNoFollowOrThrow(it.toPath()) }
    ) return true
    // The empty registry is the durable clean-state sentinel, not pending recovery.
    // Production and diagnostics must use the same parsed-path semantics.
    if (BackupArchive.readRestoreTempRegistryForDiagnostics(registryFile).isNotEmpty()) return true
    // Only NoSuchFileException means absence. Permission/inspection failures propagate
    // to diagnostics instead of being misreported as a clean recovery state.
    val replacementTemps = Files.walk(filesDirectory.toPath()).use { paths ->
        paths.anyMatch { path ->
            path.fileName?.toString()?.endsWith(".restore-tmp") == true &&
                pathExistsNoFollowOrThrow(path)
        }
    }
    if (replacementTemps) return true
    val stale = cacheDirectory.listFiles { file ->
        (file.name.startsWith("glafira-rollback-recovery-") ||
            file.name.startsWith("glafira-committed-rollback-verify-") ||
            file.name.startsWith("glafira-uncommitted-rollback-verify-")) && file.name.endsWith(".tmp")
    } ?: throw java.io.IOException("Could not inspect rollback recovery cache directory.")
    return stale.any { pathExistsNoFollowOrThrow(it.toPath()) }
}

/** Capture only structural accessibility metadata; never read text or content descriptions. */
internal fun formatHierarchySummary(
    lines: List<String>,
    maximumNodes: Int,
    maximumCharacters: Int,
    nodesOmitted: Boolean
): String {
    require(maximumNodes > 0) { "Hierarchy node limit must be positive." }
    require(maximumCharacters > 0) { "Hierarchy character limit must be positive." }
    val retained = lines.take(maximumNodes)
    val complete = retained.joinToString("")
    val retainedLength = retained.fold(0L) { total, line ->
        (total + line.length).coerceAtMost(maximumCharacters.toLong() + 1L)
    }
    val needsNotice = nodesOmitted || lines.size > maximumNodes || retainedLength > maximumCharacters
    if (!needsNotice) return complete

    fun notice(visited: Int) = "<hierarchy summary bounded; nodes=$visited>\n"
    val minimumNoticeLength = notice(1).length
    if (maximumCharacters < minimumNoticeLength) {
        return "<truncated>".take(maximumCharacters)
    }

    // Start with a one-digit count so a large configured node cap does not reserve
    // characters for nodes that were never visited. If the actual count needs more
    // digits, shrink the body budget and recompute; never expand into a later sibling
    // after an exact body boundary has already been reached.
    var bodyLimit = maximumCharacters - minimumNoticeLength
    var body = ""
    var visited = 0
    repeat(maximumNodes.toString().length + 2) {
        val output = StringBuilder()
        var emitted = 0
        for ((index, line) in retained.withIndex()) {
            if (output.length >= bodyLimit) {
                if (retained.drop(index).any { it.isNotEmpty() }) break
                break
            }
            emitted++
            val remaining = bodyLimit - output.length
            if (line.length > remaining) {
                output.append(line.take(remaining))
                break
            }
            output.append(line)
        }
        body = output.toString()
        visited = emitted
        val actualBodyLimit = maximumCharacters - notice(visited).length
        if (actualBodyLimit >= bodyLimit) return@repeat
        bodyLimit = actualBodyLimit.coerceAtLeast(0)
    }
    val suffix = notice(visited)
    if (body.length + suffix.length > maximumCharacters) {
        body = body.take((maximumCharacters - suffix.length).coerceAtLeast(0))
    }
    return body + suffix
}
internal fun noActiveAccessibilityRootSummary(maximumCharacters: Int): String {
    require(maximumCharacters > 0) { "Hierarchy character limit must be positive." }
    return "<no active accessibility root>".take(maximumCharacters)
}

internal fun captureSafeWindowHierarchy(maximumNodes: Int = 300, maximumCharacters: Int = 12_000): String {
    require(maximumNodes > 0) { "Hierarchy node limit must be positive." }
    require(maximumCharacters > 0) { "Hierarchy character limit must be positive." }
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
        ?: return noActiveAccessibilityRootSummary(maximumCharacters)
    val lines = ArrayList<String>()
    var nodesOmitted = false
    val maximumTraversalDepth = 64
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (lines.size >= maximumNodes) {
            nodesOmitted = true
            return
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        lines += buildString {
            append("  ".repeat(depth.coerceAtMost(16)))
                .append(node.className ?: "unknown")
                .append(" id=").append(node.viewIdResourceName ?: "-")
                .append(" bounds=").append(bounds.flattenToString())
                .append(" clickable=").append(node.isClickable)
                .append(" enabled=").append(node.isEnabled)
                .append(" children=").append(node.childCount)
                .append('\n')
        }
        if (depth >= maximumTraversalDepth) {
            if (node.childCount > 0) nodesOmitted = true
            return
        }
        for (index in 0 until node.childCount) {
            if (lines.size >= maximumNodes) {
                nodesOmitted = true
                break
            }
            val child = node.getChild(index) ?: continue
            try {
                visit(child, depth + 1)
            } finally {
                child.recycle()
            }
            if (lines.size >= maximumNodes) {
                if (index + 1 < node.childCount) nodesOmitted = true
                break
            }
        }
    }
    try {
        visit(root, 0)
        return formatHierarchySummary(lines, maximumNodes, maximumCharacters, nodesOmitted)
    } finally {
        root.recycle()
    }
}

internal fun collectHomeScreenDiagnostics(
    device: UiDevice,
    context: Context,
    waitStatus: String = "not recorded",
    captureHierarchy: () -> String = ::captureSafeWindowHierarchy,
    recoveryState: () -> Boolean = { recoveryPendingForDiagnostics(context) }
): String {
    val hierarchy = runCatching(captureHierarchy).getOrElse {
        "<hierarchy unavailable: ${it.javaClass.simpleName}>"
    }
    val recoveryArtifactState = runCatching { recoveryState().toString() }
        .getOrElse { "error: ${it.javaClass.simpleName}" }
    val biometricPreferenceState = runCatching { isBiometricEnabled(context).toString() }
        .getOrElse { "error: ${it.javaClass.simpleName}" }
    // Persisted settings are not proof that a gate is currently blocking this Activity.
    // The helper cannot observe the private in-memory authentication state, so report unknown.
    return "recoveryArtifact=$recoveryArtifactState, biometricPreference=$biometricPreferenceState, workspaceGate=unknown, wait=$waitStatus. Safe window structure: $hierarchy"
}

internal fun awaitHomeScreen(
    device: UiDevice,
    context: Context,
    timeoutMillis: Long = 20_000,
    waitForIdle: () -> Unit = {
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(500, 5_000)
    },
    waitForWorkspace: () -> Boolean = {
        device.wait(Until.hasObject(By.descContains("Открыть очередь задач")), timeoutMillis)
    },
    captureHierarchy: () -> String = ::captureSafeWindowHierarchy
) {
    val idleWait = runCatching(waitForIdle)
    val accessibilityWait = runCatching(waitForWorkspace)
    if (accessibilityWait.getOrNull() == true) {
        val idleFailure = idleWait.exceptionOrNull()
        if (idleFailure == null || idleFailure is java.util.concurrent.TimeoutException) return
        throw IllegalStateException(
            "Home workspace became accessible, but the idle wait failed unexpectedly: ${idleFailure.javaClass.simpleName}",
            idleFailure
        )
    }

    val idleStatus = idleWait.exceptionOrNull()?.let { "error: ${it.javaClass.simpleName}" } ?: "completed"
    val accessibilityStatus = accessibilityWait.exceptionOrNull()?.let { "error: ${it.javaClass.simpleName}" } ?: "timed out"
    val waitStatus = "idle=$idleStatus, accessibility=$accessibilityStatus"
    val diagnostics = runCatching {
        collectHomeScreenDiagnostics(device, context, waitStatus, captureHierarchy)
    }.getOrElse {
        "recovery=unavailable, biometric=unavailable, wait=$waitStatus, hierarchy unavailable: ${it.javaClass.simpleName}"
    }
    val accessibilityFailure = accessibilityWait.exceptionOrNull()
    val idleFailure = idleWait.exceptionOrNull()
    val failure = IllegalStateException(
        "Home workspace did not become accessible. $diagnostics",
        accessibilityFailure ?: idleFailure
    )
    if (accessibilityFailure != null && idleFailure != null && accessibilityFailure !== idleFailure) {
        failure.addSuppressed(idleFailure)
    }
    throw failure
}
