package com.micronizationlab.glafira

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.util.ArrayDeque
import kotlinx.coroutines.runBlocking
import java.util.UUID


internal object UiSmokeTestPreferenceLock {
    private val lock = java.util.concurrent.locks.ReentrantLock(true)
    fun acquire() = lock.lock()
    fun release() = lock.unlock()
}

internal fun <T> withUiSmokePreferenceLock(block: () -> T): T {
    UiSmokeTestPreferenceLock.acquire()
    return try {
        block()
    } finally {
        UiSmokeTestPreferenceLock.release()
    }
}

internal fun <T> withCoreMaintenanceReadOnlyLock(block: () -> T): T =
    kotlinx.coroutines.runBlocking { GlafiraCoreMaintenanceGate.withExclusiveReadOnly { block() } }

internal fun <T> withRecoveryLaunchGuard(context: Context, block: () -> T): T =
    withCoreMaintenanceReadOnlyLock {
        requireCleanRecoveryStateForUiSmokeTest(context)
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

private fun pathExistsNoFollowOrThrow(path: java.nio.file.Path): Boolean = try {
    Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    true
} catch (_: java.nio.file.NoSuchFileException) {
    false
} catch (error: Exception) {
    throw IOException("Could not inspect recovery artifact: $path", error)
}

private fun syncSmokeTestParentDirectory(path: Path) {
    val parent = path.toAbsolutePath().normalize().parent
        ?: throw IOException("Smoke-test recovery artifact has no parent directory.")
    val descriptor = android.system.Os.open(parent.toString(), android.system.OsConstants.O_RDONLY, 0)
    try {
        android.system.Os.fsync(descriptor)
    } finally {
        android.system.Os.close(descriptor)
    }
}

private const val PROJECT_RESTORE_TEMP_PREFIX = ".android-ui-smoke-restore-"
private const val PROJECT_RESTORE_MANIFEST = ".android-ui-smoke-restore-manifest"
private const val MAX_UI_SMOKE_SNAPSHOT_BYTES = 16 * 1024

/** Read a small recovery record without unbounded allocation or replacement-character decoding. */
private fun readStrictBoundedUtf8(path: Path, maximumBytes: Int = MAX_UI_SMOKE_SNAPSHOT_BYTES): String {
    val bytes = Files.newInputStream(path).use { input ->
        val output = java.io.ByteArrayOutputStream(minOf(maximumBytes, 4_096))
        val buffer = ByteArray(4_096)
        var total = 0
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, maximumBytes + 1 - total))
            if (count < 0) break
            if (count == 0) continue
            total += count
            if (total > maximumBytes) throw IOException("UI smoke-test recovery record exceeds its size limit.")
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (error: java.nio.charset.CharacterCodingException) {
        throw IOException("UI smoke-test recovery record is not valid UTF-8.", error)
    }
}

private fun isManagedProjectSmokeFile(name: String): Boolean =
    name == "projects.json" || name.startsWith("projects.json.") ||
        name == "deleted_projects.json" || name.startsWith("deleted_projects.json.") ||
        name == "storage_diagnostics.log"

internal fun stageProjectFileRestores(filesDir: File, originals: Map<String, ByteArray>) {
    val manifest = File(filesDir, PROJECT_RESTORE_MANIFEST)
    val temporaryManifest = File(filesDir, "$PROJECT_RESTORE_MANIFEST.tmp")
    if (pathExistsNoFollowOrThrow(manifest.toPath()) ||
        pathExistsNoFollowOrThrow(temporaryManifest.toPath())
    ) throw IOException("A project restore manifest already exists; refusing to overwrite recovery evidence.")
    originals.keys.forEach { name ->
        require(isManagedProjectSmokeFile(name) && File(name).name == name)
        val temporary = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.tmp")
        val staging = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.staging")
        if (pathExistsNoFollowOrThrow(temporary.toPath()) || pathExistsNoFollowOrThrow(staging.toPath())) {
            throw IOException("A project restore record already exists; refusing to replace recovery evidence: $name")
        }
    }
    // Publish the ownership manifest before writing any file records. If the process dies
    // during staging, recovery knows exactly which partial records belong to this transaction.
    val encodedNames = originals.keys.sorted().joinToString("\n") {
        android.util.Base64.encodeToString(it.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
    }
    FileOutputStream(temporaryManifest).use { stream ->
        stream.write(encodedNames.toByteArray(Charsets.UTF_8))
        stream.fd.sync()
    }
    Files.move(temporaryManifest.toPath(), manifest.toPath(), StandardCopyOption.ATOMIC_MOVE)
    syncSmokeTestParentDirectory(manifest.toPath())
    originals.forEach { (name, bytes) ->
        val temporary = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.tmp")
        val staging = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.staging")
        check(staging.createNewFile()) { "Could not exclusively create project restore staging record: $name" }
        FileOutputStream(staging, false).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        Files.move(staging.toPath(), temporary.toPath(), StandardCopyOption.ATOMIC_MOVE)
        syncSmokeTestParentDirectory(temporary.toPath())
    }
}
internal fun recoverInterruptedProjectFileRestores(filesDir: File) {
    val manifest = File(filesDir, PROJECT_RESTORE_MANIFEST)
    val temporaryManifest = File(filesDir, "$PROJECT_RESTORE_MANIFEST.tmp")
    val pending = filesDir.listFiles { file ->
        file.name.startsWith(PROJECT_RESTORE_TEMP_PREFIX) &&
            (file.name.endsWith(".tmp") || file.name.endsWith(".staging"))
    } ?: throw IOException("Could not enumerate interrupted project-file restore records.")
    val manifestExists = pathExistsNoFollowOrThrow(manifest.toPath())
    val temporaryManifestExists = pathExistsNoFollowOrThrow(temporaryManifest.toPath())
    if (!manifestExists && temporaryManifestExists && pending.isEmpty()) {
        if (Files.isSymbolicLink(temporaryManifest.toPath()) ||
            !Files.isRegularFile(temporaryManifest.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) throw IOException("Unsafe unpublished project restore manifest.")
        check(temporaryManifest.delete()) { "Could not remove an unpublished project restore manifest." }
        syncSmokeTestParentDirectory(temporaryManifest.toPath())
        return
    }
    if (pending.isNotEmpty() && !manifestExists) {
        throw IOException("Project restore records exist without their manifest; refusing destructive recovery.")
    }
    if (!manifestExists) {
        if (temporaryManifestExists) throw IOException("Unpublished project restore manifest is ambiguous; preserving it.")
        return
    }
    if (temporaryManifestExists) throw IOException("A second project restore manifest appeared; preserving recovery evidence.")
    if (Files.isSymbolicLink(manifest.toPath()) ||
        !Files.isRegularFile(manifest.toPath(), LinkOption.NOFOLLOW_LINKS)
    ) throw IOException("Unsafe project restore manifest.")
    val encodedNames = manifest.readLines(Charsets.UTF_8).filter(String::isNotBlank)
    val decodedNames = encodedNames.map {
        String(android.util.Base64.decode(it, android.util.Base64.NO_WRAP), Charsets.UTF_8)
    }
    if (decodedNames.size != decodedNames.toSet().size) {
        throw IOException("Project restore manifest contains duplicate file records.")
    }
    val originalNames = decodedNames.toSet()
    if (originalNames.any { !isManagedProjectSmokeFile(it) || File(it).name != it }) {
        throw IOException("Project restore manifest contains an unsafe path.")
    }
    val expectedTempNames = originalNames.map { "$PROJECT_RESTORE_TEMP_PREFIX$it.tmp" }.toSet()
    val expectedStagingNames = originalNames.map { "$PROJECT_RESTORE_TEMP_PREFIX$it.staging" }.toSet()
    val allowedPendingNames = expectedTempNames + expectedStagingNames
    val actualPendingNames = pending.map { it.name }.toSet()
    if (actualPendingNames.any { it !in allowedPendingNames }) {
        throw IOException("Unlisted project restore records exist; refusing to modify project files.")
    }
    originalNames.forEach { name ->
        val temporary = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.tmp")
        val staging = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.staging")
        val temporaryExists = pathExistsNoFollowOrThrow(temporary.toPath())
        val stagingExists = pathExistsNoFollowOrThrow(staging.toPath())
        if (temporaryExists && stagingExists) {
            throw IOException("Both staged and published project restore records exist for $name; preserving evidence.")
        }
        if (temporaryExists && (Files.isSymbolicLink(temporary.toPath()) ||
                !Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS))) {
            throw IOException("Unsafe original project restore record: $name")
        }
        if (stagingExists && (Files.isSymbolicLink(staging.toPath()) ||
                !Files.isRegularFile(staging.toPath(), LinkOption.NOFOLLOW_LINKS))) {
            throw IOException("Unsafe partial project restore staging record: $name")
        }
        val target = File(filesDir, name)
        val targetExists = pathExistsNoFollowOrThrow(target.toPath())
        if (targetExists && (Files.isSymbolicLink(target.toPath()) ||
                !Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS))) {
            throw IOException("Unsafe original project target blocks recovery: $name")
        }
        if (stagingExists && !targetExists) {
            throw IOException("Original project target is missing while its staging record is incomplete: $name")
        }
        if (!temporaryExists && !stagingExists && !targetExists) {
            throw IOException("Missing original project restore data: $name")
        }
    }
    val current = filesDir.listFiles { file -> isManagedProjectSmokeFile(file.name) }
        ?: throw IOException("Could not enumerate managed project files during recovery.")
    current.forEach { file ->
        if (Files.isSymbolicLink(file.toPath()) || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Unsafe project file blocks interrupted smoke-test recovery: ${file.name}")
        }
    }
    // A .staging record is written before an atomic rename to .tmp. Restore has not started
    // while any .staging record exists, so the original target remains authoritative.
    originalNames.forEach { name ->
        val staging = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.staging")
        if (pathExistsNoFollowOrThrow(staging.toPath())) {
            check(staging.delete()) { "Could not remove partial project restore staging record: $name" }
        }
    }
    current.filterNot { it.name in originalNames }.forEach { file ->
        check(file.delete()) { "Could not remove a project file created by the interrupted smoke test." }
    }
    originalNames.forEach { name ->
        val temporary = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.tmp")
        val target = File(filesDir, name)
        if (pathExistsNoFollowOrThrow(temporary.toPath())) {
            Files.move(temporary.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }
    val remaining = filesDir.listFiles { file ->
        file.name.startsWith(PROJECT_RESTORE_TEMP_PREFIX) &&
            (file.name.endsWith(".tmp") || file.name.endsWith(".staging"))
    } ?: throw IOException("Could not verify project restore record cleanup.")
    if (remaining.isNotEmpty()) throw IOException("Project restore records remain after recovery; preserving manifest.")
    syncSmokeTestParentDirectory(manifest.toPath())
    check(manifest.delete()) { "Could not retire the project restore manifest." }
    syncSmokeTestParentDirectory(manifest.toPath())
}
internal fun completeProjectFileRestores(filesDir: File) {
    val pending = filesDir.listFiles { file ->
        file.name.startsWith(PROJECT_RESTORE_TEMP_PREFIX) &&
            (file.name.endsWith(".tmp") || file.name.endsWith(".staging"))
    } ?: throw IOException("Could not enumerate project restore records.")
    check(pending.isEmpty()) { "Project restore records remain after restoration." }
    val manifest = File(filesDir, PROJECT_RESTORE_MANIFEST)
    val temporaryManifest = File(filesDir, "$PROJECT_RESTORE_MANIFEST.tmp")
    check(!pathExistsNoFollowOrThrow(temporaryManifest.toPath())) {
        "An unpublished project restore manifest remains after restoration."
    }
    if (pathExistsNoFollowOrThrow(manifest.toPath())) {
        check(!Files.isSymbolicLink(manifest.toPath()) &&
            Files.isRegularFile(manifest.toPath(), LinkOption.NOFOLLOW_LINKS) && manifest.delete()) {
            "Could not retire the completed project restore manifest."
        }
        syncSmokeTestParentDirectory(manifest.toPath())
    }
}
internal fun restoreProjectFileAtomically(filesDir: File, name: String, bytes: ByteArray) {
    require(isManagedProjectSmokeFile(name) && File(name).name == name)
    val temporary = File(filesDir, "$PROJECT_RESTORE_TEMP_PREFIX$name.tmp")
    if (!Files.exists(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        FileOutputStream(temporary).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
    }
    if (Files.isSymbolicLink(temporary.toPath()) ||
        !Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)
    ) throw IOException("Unsafe project-file restore temp; refusing to overwrite it.")
    Files.move(temporary.toPath(), File(filesDir, name).toPath(),
        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    syncSmokeTestParentDirectory(temporary.toPath())
}

internal fun requireCleanRecoveryStateForUiSmokeTest(context: Context) {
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

internal fun requireNoPendingRecoveryForUiSmokeTest(context: Context) {
    withRecoveryLaunchGuard(context) { Unit }
}

/**
 * Attempt both independent preference recoveries before launching the app.
 * A damaged backup-tree record must not prevent a valid biometric record from replaying.
 */
internal fun recoverUiSmokeTestPreferences(
    context: Context,
    recoverBackupTree: () -> Unit = { recoverInterruptedBackupTreePreference(context) },
    recoverBiometric: () -> Unit = { recoverInterruptedBiometricPreference(context) }
) {
    var primaryFailure: Throwable? = null
    listOf(recoverBackupTree, recoverBiometric).forEach { recover ->
        try {
            recover()
        } catch (failure: Throwable) {
            val primary = primaryFailure
            if (primary == null) primaryFailure = failure
            else if (primary !== failure) primary.addSuppressed(failure)
        }
    }
    primaryFailure?.let {
        throw IllegalStateException("Could not recover all UI smoke-test preference records; app launch is blocked.", it)
    }
}

private const val UI_SMOKE_RECOVERY_PREFS = "glafira_ui_smoke_recovery"

private fun biometricSmokeSnapshotFile(context: Context) =
    File(context.noBackupFilesDir, "android-ui-smoke-biometric.snapshot")

private fun backupTreeSmokeSnapshotFile(context: Context) =
    File(context.noBackupFilesDir, "android-ui-smoke-backup-tree.snapshot")

/** Persist the original backup destination before the Backup Settings smoke test clears it. */
internal fun persistBackupTreePreferenceSnapshot(context: Context, present: Boolean, value: String?) {
    val snapshot = backupTreeSmokeSnapshotFile(context)
    val temporary = File(snapshot.path + ".tmp")
    check(!Files.isSymbolicLink(snapshot.toPath()) && !Files.isSymbolicLink(temporary.toPath())) {
        "Refusing to follow a backup-tree smoke snapshot symlink."
    }
    if (temporary.exists()) check(temporary.isFile && temporary.delete()) {
        "Could not remove an abandoned backup-tree smoke snapshot temp."
    }
    val encoded = if (present) {
        "present:" + android.util.Base64.encodeToString(
            (value ?: "").toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )
    } else "absent"
    FileOutputStream(temporary).use { output ->
        output.write(encoded.toByteArray(Charsets.UTF_8))
        output.fd.sync()
    }
    try {
        Files.move(temporary.toPath(), snapshot.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary.toPath(), snapshot.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    // The snapshot is the only durable recovery record after this rename.
    syncSmokeTestParentDirectory(snapshot.toPath())
}

/** Restore a backup destination left by an interrupted Backup Settings smoke test. */
internal fun recoverInterruptedBackupTreePreference(context: Context) {
    val snapshot = backupTreeSmokeSnapshotFile(context)
    val temporary = File(snapshot.path + ".tmp")
    if (Files.isSymbolicLink(snapshot.toPath()) || Files.isSymbolicLink(temporary.toPath())) {
        throw IOException("Refusing to follow a backup-tree smoke snapshot symlink.")
    }
    val snapshotExists = pathExistsNoFollowOrThrow(snapshot.toPath())
    val temporaryExists = pathExistsNoFollowOrThrow(temporary.toPath())
    if (!snapshotExists) {
        if (temporaryExists) {
            if (!Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Abandoned backup-tree smoke snapshot temp is not a regular file.")
            }
            check(temporary.delete()) { "Could not remove an abandoned backup-tree smoke snapshot temp." }
            syncSmokeTestParentDirectory(temporary.toPath())
        }
        return
    }
    if (!Files.isRegularFile(snapshot.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        throw IOException("Backup-tree smoke snapshot is not a regular file.")
    }
    if (temporaryExists && !Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        throw IOException("Backup-tree smoke snapshot temp is not a regular file; preserving recovery snapshot.")
    }
    val payload = readStrictBoundedUtf8(snapshot.toPath())
    val backupPreferences = context.getSharedPreferences(GlafiraBackupWorker.BACKUP_PREFS, Context.MODE_PRIVATE)
    val editor = backupPreferences.edit()
    when {
        payload == "absent" -> editor.remove(GlafiraBackupWorker.KEY_TREE_URI)
        payload.startsWith("present:") -> {
            val encoded = payload.removePrefix("present:")
            val decoded = try {
                android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
            } catch (error: IllegalArgumentException) {
                throw IOException("Backup-tree smoke snapshot contains invalid Base64.", error)
            }
            val uri = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(decoded)).toString()
            } catch (error: java.nio.charset.CharacterCodingException) {
                throw IOException("Backup-tree smoke snapshot URI is not valid UTF-8.", error)
            }
            if (uri.isBlank()) throw IOException("Backup-tree smoke snapshot URI is empty.")
            editor.putString(GlafiraBackupWorker.KEY_TREE_URI, uri)
        }
        else -> throw IOException("Backup-tree smoke snapshot is malformed; refusing to overwrite the preference.")
    }
    check(editor.commit()) { "Could not recover backup destination after interrupted smoke test." }
    // Keep the published snapshot until every temporary record has been removed durably.
    if (temporaryExists) {
        check(temporary.delete()) { "Could not remove stale backup-tree smoke snapshot temp." }
        syncSmokeTestParentDirectory(temporary.toPath())
    }
    check(snapshot.delete()) { "Could not remove recovered backup-tree smoke snapshot." }
    syncSmokeTestParentDirectory(snapshot.toPath())
}
internal fun clearBackupTreePreferenceSnapshot(context: Context) {
    val snapshot = backupTreeSmokeSnapshotFile(context)
    check(!Files.isSymbolicLink(snapshot.toPath())) { "Refusing to delete a backup-tree smoke snapshot symlink." }
    check(!snapshot.exists() || snapshot.delete()) { "Could not remove backup-tree smoke snapshot." }
    syncSmokeTestParentDirectory(snapshot.toPath())
}

/** Persist the original setting before a smoke test mutates it, so a killed test can be recovered. */
internal fun persistBiometricPreferenceSnapshot(context: Context, present: Boolean, value: Boolean) {
    val snapshot = biometricSmokeSnapshotFile(context)
    val temporary = File(snapshot.path + ".tmp")
    if (Files.isSymbolicLink(snapshot.toPath()) || Files.isSymbolicLink(temporary.toPath())) {
        error("Refusing to follow a biometric smoke snapshot symlink.")
    }
    if (temporary.exists()) {
        check(temporary.isFile && temporary.delete()) {
            "Could not remove an abandoned biometric smoke snapshot temp."
        }
    }
    val payload = if (present) "present:$value" else "absent"
    FileOutputStream(temporary).use { output ->
        output.write(payload.toByteArray(Charsets.UTF_8))
        output.fd.sync()
    }
    try {
        Files.move(
            temporary.toPath(),
            snapshot.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary.toPath(), snapshot.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    // Do not mutate biometric preferences until the recovery record's directory entry is durable.
    syncSmokeTestParentDirectory(snapshot.toPath())
}

private fun activeUiSmokeActivities(): Set<Activity> {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var activities: Set<Activity> = emptySet()
    instrumentation.runOnMainSync {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        activities = listOf(
            Stage.PRE_ON_CREATE, Stage.CREATED, Stage.STARTED, Stage.RESUMED,
            Stage.PAUSED, Stage.STOPPED, Stage.RESTARTED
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
        instrumentation.runOnMainSync { anyAlive = activities.any { !it.isDestroyed } }
        if (!anyAlive) return
        check(SystemClock.uptimeMillis() < deadline) {
            "A UI smoke-test Activity did not reach destruction before its recovery snapshot was cleared."
        }
        SystemClock.sleep(50L)
    }
}

/** Restore the setting and prove that all pre-existing app tasks have been destroyed before clearing recovery state. */
internal fun restoreBiometricPreferenceAndRelock(
    context: Context,
    preferences: android.content.SharedPreferences,
    originalPresent: Boolean,
    originalValue: Boolean,
    clearSnapshot: Boolean = true,
    commitPreference: (android.content.SharedPreferences.Editor) -> Boolean = { it.commit() },
    shutdownActivities: (Context) -> Unit = { app ->
        val activities = activeUiSmokeActivities()
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        manager.appTasks.forEach { it.finishAndRemoveTask() }
        awaitUiSmokeActivitiesDestroyed(activities)
    }
): Boolean {
    var failure: Throwable? = null
    try {
        val editor = preferences.edit()
        if (originalPresent) editor.putBoolean("biometric_enabled", originalValue)
        else editor.remove("biometric_enabled")
        check(commitPreference(editor)) { "Could not restore biometric preference after UI smoke test." }
    } catch (error: Throwable) {
        failure = error
    } finally {
        try {
            shutdownActivities(context)
        } catch (shutdownFailure: Throwable) {
            if (failure == null) failure = shutdownFailure
            else if (failure !== shutdownFailure) failure!!.addSuppressed(shutdownFailure)
        }
    }
    if (failure != null) throw failure!!
    if (clearSnapshot) clearBiometricPreferenceSnapshot(context)
    return true
}

/** Restore legacy SharedPreferences recovery records left by older smoke-test builds. */
internal fun recoverLegacyBiometricPreference(context: Context) {
    val state = context.getSharedPreferences(UI_SMOKE_RECOVERY_PREFS, Context.MODE_PRIVATE)
    if (!state.getBoolean("pending", false)) return
    val present = state.getBoolean("original_biometric_present", true)
    val value = state.getBoolean("original_biometric", false)
    val fileSnapshot = biometricSmokeSnapshotFile(context)
    if (Files.exists(fileSnapshot.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        check(!Files.isSymbolicLink(fileSnapshot.toPath()) &&
            Files.isRegularFile(fileSnapshot.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) { "Unsafe biometric smoke snapshot; refusing to modify either recovery record." }
        val fileValue = when (fileSnapshot.readText(Charsets.UTF_8)) {
            "absent" -> false to false
            "present:true" -> true to true
            "present:false" -> true to false
            else -> error("Biometric smoke snapshot is malformed; refusing to modify either recovery record.")
        }
        check(fileValue.first == present && (!present || fileValue.second == value)) {
            "Conflicting legacy and file-backed biometric recovery records; refusing to overwrite either record."
        }
    }
    restoreBiometricPreferenceAndRelock(
        context,
        context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE),
        present,
        value,
        clearSnapshot = false
    )
    check(state.edit().clear().commit()) {
        "Could not clear the legacy UI smoke-test recovery snapshot."
    }
}

/** Restore a snapshot left by a process-killed smoke test before starting another test. */
internal fun recoverInterruptedBiometricPreference(context: Context) {
    recoverLegacyBiometricPreference(context)
    val snapshot = biometricSmokeSnapshotFile(context)
    val temporary = File(snapshot.path + ".tmp")
    if (Files.isSymbolicLink(snapshot.toPath()) || Files.isSymbolicLink(temporary.toPath())) {
        throw IOException("Refusing to follow a biometric smoke snapshot symlink.")
    }
    val snapshotExists = pathExistsNoFollowOrThrow(snapshot.toPath())
    val temporaryExists = pathExistsNoFollowOrThrow(temporary.toPath())
    if (!snapshotExists) {
        if (temporaryExists) {
            if (!Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Abandoned biometric smoke snapshot temp is not a regular file.")
            }
            check(temporary.delete()) { "Could not remove an abandoned biometric smoke snapshot temp." }
            syncSmokeTestParentDirectory(temporary.toPath())
        }
        return
    }
    if (!Files.isRegularFile(snapshot.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        throw IOException("Biometric smoke snapshot is not a regular file.")
    }
    if (temporaryExists && !Files.isRegularFile(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        throw IOException("Biometric smoke snapshot temp is not a regular file; preserving recovery snapshot.")
    }
    val payload = readStrictBoundedUtf8(snapshot.toPath())
    val (present, value) = when (payload) {
        "absent" -> false to false
        "present:true" -> true to true
        "present:false" -> true to false
        else -> throw IOException("Biometric smoke snapshot is malformed; refusing to overwrite the preference.")
    }
    restoreBiometricPreferenceAndRelock(
        context,
        context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE),
        present,
        value,
        clearSnapshot = false
    )
    // Do not discard the durable recovery record until temp cleanup and its directory fsync succeed.
    if (temporaryExists) {
        check(temporary.delete()) { "Could not remove stale biometric smoke snapshot temp." }
        syncSmokeTestParentDirectory(temporary.toPath())
    }
    check(snapshot.delete()) { "Could not remove recovered biometric smoke snapshot." }
    syncSmokeTestParentDirectory(snapshot.toPath())
}
/** Remove the durable snapshot only after the in-memory preference has been restored. */
internal fun clearBiometricPreferenceSnapshot(context: Context) {
    val snapshot = biometricSmokeSnapshotFile(context)
    if (Files.isSymbolicLink(snapshot.toPath())) error("Refusing to delete a biometric smoke snapshot symlink.")
    check(!snapshot.exists() || snapshot.delete()) { "Could not remove biometric smoke snapshot." }
    syncSmokeTestParentDirectory(snapshot.toPath())
}

/** Preserve the primary test failure if restoring a fixture preference also fails. */
internal fun restorePreferencePreservingFailure(primaryFailure: Throwable?, restore: () -> Boolean) {
    val restoreFailure = runCatching {
        check(restore()) { "Could not restore the original UI smoke-test preferences" }
    }.exceptionOrNull() ?: return
    if (primaryFailure != null) {
        if (primaryFailure !== restoreFailure) primaryFailure.addSuppressed(restoreFailure)
    } else {
        throw restoreFailure
    }
}

/** Always attempt preference restoration, even when fixture cleanup fails. */
internal fun cleanupAndRestorePreservingFailure(
    primaryFailure: Throwable?,
    cleanup: () -> Unit,
    restore: () -> Boolean
) {
    val cleanupFailure = runCatching(cleanup).exceptionOrNull()
    val failureToPreserve = primaryFailure ?: cleanupFailure
    if (primaryFailure != null && cleanupFailure != null && primaryFailure !== cleanupFailure) {
        primaryFailure.addSuppressed(cleanupFailure)
    }
    restorePreferencePreservingFailure(failureToPreserve, restore)
    if (primaryFailure == null && cleanupFailure != null) {
        throw cleanupFailure
    }
}

/**
 * Format bounded structural hierarchy lines supplied by the caller.
 * This formatter does not capture a window or inspect startup-gate state.
 */
internal fun formatSafeHierarchySummary(
    lines: List<String>,
    maximumNodes: Int,
    maximumCharacters: Int,
    nodesOmitted: Boolean
): String {
    require(maximumNodes >= 0) { "maximumNodes must not be negative." }
    require(maximumCharacters >= 0) { "maximumCharacters must not be negative." }
    if (maximumCharacters == 0) return ""
    val retained = lines.take(maximumNodes)
    val completeBody = retained.joinToString("")
    val truncated = nodesOmitted || lines.size > maximumNodes || completeBody.length > maximumCharacters
    if (!truncated) return completeBody
    val marker = "<hierarchy summary truncated>".take(maximumCharacters)
    val bodyBudget = (maximumCharacters - marker.length).coerceAtLeast(0)
    return completeBody.take(bodyBudget) + marker
}

/** Capture only structural accessibility metadata; text and content descriptions are never read or persisted. */
internal fun captureSafeWindowHierarchy(maximumNodes: Int = 300, maximumCharacters: Int = 12_000): String {
    require(maximumNodes >= 0) { "maximumNodes must not be negative." }
    require(maximumCharacters >= 0) { "maximumCharacters must not be negative." }
    val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
        ?: return "<no active accessibility root>".take(maximumCharacters)
    val lines = ArrayList<String>()
    var omitted = false
    fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (lines.size >= maximumNodes) { omitted = true; return }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        lines += buildString {
            append("  ".repeat(depth.coerceAtMost(16)))
            append(node.className ?: "unknown")
            append(" id=").append(node.viewIdResourceName ?: "-")
            append(" bounds=").append(bounds.flattenToString())
            append(" clickable=").append(node.isClickable)
            append(" enabled=").append(node.isEnabled)
            append(" children=").append(node.childCount).append('\n')
        }
        if (depth >= 64) { if (node.childCount > 0) omitted = true; return }
        for (index in 0 until node.childCount) {
            if (lines.size >= maximumNodes) { omitted = true; break }
            val child = node.getChild(index) ?: continue
            try { visit(child, depth + 1) } finally { child.recycle() }
        }
    }
    try { visit(root, 0); return formatSafeHierarchySummary(lines, maximumNodes, maximumCharacters, omitted) }
    finally { root.recycle() }
}

internal fun collectHomeScreenDiagnostics(
    device: UiDevice,
    context: Context,
    waitStatus: String = "not recorded",
    captureHierarchy: () -> String = ::captureSafeWindowHierarchy
): String {
    val hierarchy = runCatching(captureHierarchy)
        .getOrElse { "<hierarchy unavailable: ${it.javaClass.simpleName}>" }
        .replace(
            Regex("""(?i)\b(text|contentDescription)\s*=\s*(?:"[^"]*"|'[^']*'|[^\s]+)"""),
            "$1=[REDACTED]"
        )
    val recoveryState = runCatching { recoveryPendingForDiagnostics(context).toString() }
        .getOrElse { "error: ${it.javaClass.simpleName}" }
    val biometricState = runCatching { isBiometricEnabled(context).toString() }
        .getOrElse { "error: ${it.javaClass.simpleName}" }
    return "recoveryArtifact=$recoveryState, biometricPreference=$biometricState, workspaceGate=unknown, wait=$waitStatus. Safe window structure: $hierarchy"
}

private fun safeWaitFailureDescription(failure: Throwable): String {
    val type = runCatching { failure.javaClass.simpleName }.getOrDefault("Throwable")
    val message = runCatching { failure.message }.getOrNull()
    return if (message.isNullOrBlank()) "error: $type" else "error: $type: $message"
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
        throw IllegalStateException("Home workspace matched, but the UI idle wait failed unexpectedly.", idleFailure)
    }
    val idleFailure = idleWait.exceptionOrNull()
    val accessibilityFailure = accessibilityWait.exceptionOrNull()
    val idleStatus = idleFailure?.let(::safeWaitFailureDescription) ?: "completed"
    val accessibilityStatus = accessibilityFailure?.let(::safeWaitFailureDescription) ?: "timed out"
    val waitStatus = "idle=$idleStatus, accessibility=$accessibilityStatus"
    val diagnostics = collectHomeScreenDiagnostics(device, context, waitStatus, captureHierarchy)
    val cause = accessibilityFailure ?: idleFailure
    val failure = IllegalStateException("Home workspace did not become accessible. $diagnostics", cause)
    if (accessibilityFailure != null && idleFailure != null && accessibilityFailure !== idleFailure) {
        failure.addSuppressed(idleFailure)
    }
    throw failure
}

/**
 * A diagnostic read must never reclaim a rollback temp file: recovery may be actively
 * decrypting it. Treat any journal or stale temp as pending without mutating filesystem state.
 */
internal fun recoveryPendingForDiagnostics(
    context: Context,
    journalDirectory: File? = null,
    snapshotDirectory: File? = null,
    registryFile: File? = null,
    cleanupMarkerFile: File? = null,
    filesDirectory: File? = null,
    cacheDirectory: File? = null
): Boolean {
    // ContextWrapper implementations used by instrumentation may intentionally have no
    // application context. Diagnostics must still inspect the exact supplied fixture.
    val appContext = context.applicationContext ?: context
    val journal = journalDirectory ?: File(appContext.noBackupFilesDir, "glafira-restore-journal")
    val snapshot = snapshotDirectory ?: File(appContext.filesDir, ".glafira-core-snapshot")
    val registry = registryFile ?: File(appContext.noBackupFilesDir, ".glafira-restore-temp-registry.json")
    val cleanupMarker = cleanupMarkerFile ?: File(appContext.noBackupFilesDir, ".glafira-restore-cleanup.pending")
    val files = filesDirectory ?: appContext.filesDir
    val cache = cacheDirectory ?: appContext.cacheDir
    val markers = listOf(
        File(journal, "restore.pending"),
        File(journal, "restore.committed"),
        cleanupMarker,
        snapshot
    )
    if (pathExistsNoFollowOrThrow(journal.toPath()) ||
        markers.any { pathExistsNoFollowOrThrow(it.toPath()) }
    ) return true
    // The empty registry is the durable clean-state sentinel, not pending recovery.
    // Production and diagnostics must use the same parsed-path semantics.
    if (BackupArchive.readRestoreTempRegistryForDiagnostics(registry).isNotEmpty()) return true
    // Only NoSuchFileException means absence. Permission/inspection failures propagate
    // to diagnostics instead of being misreported as a clean recovery state.
    val replacementTemps = Files.walk(files.toPath()).use { paths ->
        paths.anyMatch { path ->
            path.fileName?.toString()?.endsWith(".restore-tmp") == true &&
                pathExistsNoFollowOrThrow(path)
        }
    }
    if (replacementTemps) return true
    val stale = cache.listFiles { file ->
        (file.name.startsWith("glafira-rollback-recovery-") ||
            file.name.startsWith("glafira-committed-rollback-verify-") ||
            file.name.startsWith("glafira-uncommitted-rollback-verify-")) && file.name.endsWith(".tmp")
    } ?: throw java.io.IOException("Could not inspect rollback recovery cache directory.")
    return stale.any { pathExistsNoFollowOrThrow(it.toPath()) }
}
/**
 * Redact every user-visible text/content description attribute while retaining structural
 * node metadata. Keep only bounded head/tail output in memory; never create a full-size
 * second copy of a potentially large hierarchy dump.
 */
internal fun readRedactedBoundedWindowHierarchy(
    file: File,
    maximumCharacters: Int = 12_000,
    maximumInputBytes: Int = 1_048_576
): String {
    require(maximumCharacters > 0) { "Hierarchy summary limit must be positive." }
    require(maximumInputBytes > 0) { "Hierarchy input limit must be positive." }
    val boundedInput = file.inputStream().use { input ->
        val output = java.io.ByteArrayOutputStream(minOf(maximumInputBytes, 8_192))
        val buffer = ByteArray(8_192)
        var total = 0
        while (total < maximumInputBytes) {
            val count = input.read(buffer, 0, minOf(buffer.size, maximumInputBytes - total))
            if (count < 0) break
            if (count == 0) continue
            output.write(buffer, 0, count)
            total += count
        }
        val truncated = input.read() != -1
        String(output.toByteArray(), Charsets.UTF_8) to truncated
    }
    val hierarchyText = boundedInput.first
    val marker = "\n<... hierarchy middle omitted to bound diagnostic memory ...>\n"
    val headLimit = maximumCharacters / 2
    val markerFits = maximumCharacters - headLimit > marker.length
    val tailLimit = if (markerFits) maximumCharacters - headLimit - marker.length else 0
    val full = StringBuilder(maximumCharacters)
    val head = StringBuilder(headLimit)
    val tail = ArrayDeque<Char>()
    val sensitiveAttributes = setOf("text", "content-desc", "hint", "tooltip-text")
    var truncated = false
    var shortTruncated = false
    var insideTag = false
    var attributeName = StringBuilder()
    var attributeNameCanMatchSensitive = true
    val maximumSensitiveAttributeLength = sensitiveAttributes.maxOf { it.length }
    var pendingAttributeName = ""
    var valueAttributeName = ""
    var quote: Char? = null
    var redactValue = false

    fun append(character: Char) {
        if (shortTruncated) return
        if (!truncated) {
            full.append(character)
            if (full.length > maximumCharacters) {
                truncated = true
                if (!markerFits) {
                    full.setLength(maximumCharacters - 1)
                    shortTruncated = true
                    return
                }
                val captured = full.toString()
                head.append(captured, 0, headLimit)
                val tailStart = captured.length - tailLimit
                for (index in tailStart until captured.length) tail.addLast(captured[index])
                full.setLength(0)
            }
        } else {
            if (tail.size == tailLimit) tail.removeFirst()
            tail.addLast(character)
        }
    }

    BufferedReader(java.io.StringReader(hierarchyText)).use { reader ->
        while (true) {
            val value = reader.read()
            if (value < 0) break
            val character = value.toChar()
            val activeQuote = quote
            if (activeQuote != null) {
                if (redactValue) {
                    if (character == activeQuote) {
                        append(character)
                        quote = null
                        redactValue = false
                        attributeName = StringBuilder()
                        attributeNameCanMatchSensitive = true
                        pendingAttributeName = ""
                        valueAttributeName = ""
                    }
                } else {
                    append(character)
                    if (character == activeQuote) {
                        quote = null
                        attributeName = StringBuilder()
                        attributeNameCanMatchSensitive = true
                        pendingAttributeName = ""
                        valueAttributeName = ""
                    }
                }
            } else if (insideTag) {
                when {
                    character == '>' -> {
                        append(character)
                        insideTag = false
                        attributeName = StringBuilder()
                        attributeNameCanMatchSensitive = true
                        pendingAttributeName = ""
                        valueAttributeName = ""
                    }
                    character == '"' || character == '\'' -> {
                        quote = character
                        redactValue = valueAttributeName in sensitiveAttributes
                        append(character)
                        if (redactValue) "[REDACTED]".forEach(::append)
                    }
                    character == '=' -> {
                        append(character)
                        valueAttributeName = if (attributeName.isNotEmpty()) {
                            attributeName.toString()
                        } else {
                            pendingAttributeName
                        }
                        attributeName = StringBuilder()
                        attributeNameCanMatchSensitive = true
                        pendingAttributeName = ""
                    }
                    character.isWhitespace() -> {
                        append(character)
                        if (attributeName.isNotEmpty()) {
                            pendingAttributeName = attributeName.toString()
                            attributeName = StringBuilder()
                        }
                        attributeNameCanMatchSensitive = true
                    }
                    character == '/' -> {
                        append(character)
                        attributeName = StringBuilder()
                        attributeNameCanMatchSensitive = true
                        pendingAttributeName = ""
                    }
                    else -> {
                        append(character)
                        if (pendingAttributeName.isNotEmpty()) pendingAttributeName = ""
                        if (attributeNameCanMatchSensitive) {
                            attributeName.append(character)
                            val candidate = attributeName.toString()
                            if (candidate.length > maximumSensitiveAttributeLength ||
                                sensitiveAttributes.none { it.startsWith(candidate) }
                            ) {
                                attributeName.setLength(0)
                                attributeNameCanMatchSensitive = false
                            }
                        }
                    }
                }
            } else {
                if (character == '<') {
                    insideTag = true
                    attributeName = StringBuilder()
                    attributeNameCanMatchSensitive = true
                    pendingAttributeName = ""
                    valueAttributeName = ""
                }
                append(character)
            }
        }
    }

    if (boundedInput.second) "\n<... hierarchy input byte limit reached ...>\n".forEach(::append)
    if (!truncated) return full.toString()
    if (shortTruncated) return full.toString() + "…"
    return head.toString() + marker + tail.joinToString("")
}

/** Best-effort overwrite before deleting raw or sanitized hierarchy files from app cache. */
internal fun eraseAndDelete(file: File, overwrite: (File) -> Unit = ::overwriteAndSyncHierarchyFile) {
    val path = file.toPath()
    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
    if (Files.isSymbolicLink(path)) {
        check(file.delete()) { "Could not remove hierarchy diagnostic symlink." }
        return
    }
    val overwriteFailure = if (file.isFile) runCatching { overwrite(file) }.exceptionOrNull() else null
    val deleteFailure = runCatching {
        check(file.delete()) { "Could not remove hierarchy diagnostic file." }
    }.exceptionOrNull()
    if (overwriteFailure != null) {
        if (deleteFailure != null && deleteFailure !== overwriteFailure) overwriteFailure.addSuppressed(deleteFailure)
        throw IOException("Hierarchy diagnostic overwrite failed; deletion was still attempted.", overwriteFailure)
    }
    deleteFailure?.let { throw it }
}

private fun overwriteAndSyncHierarchyFile(file: File) {
    RandomAccessFile(file, "rw").use { target ->
        val zeros = ByteArray(8_192)
        var remaining = target.length()
        target.seek(0L)
        while (remaining > 0L) {
            val count = minOf(remaining, zeros.size.toLong()).toInt()
            target.write(zeros, 0, count)
            remaining -= count
        }
        target.fd.sync()
    }
}

/** Read at most four bytes per output character, preserving the head and tail of huge dumps. */
internal fun readBoundedWindowHierarchy(
    file: File,
    maximumCharacters: Int = 12_000,
    readRange: (File, Long, Int) -> String = ::readUtf8Range
): String {
    require(maximumCharacters > 0) { "Hierarchy summary limit must be positive." }
    val maximumBytes = maximumCharacters.toLong() * 4L
    val length = file.length()
    if (length <= maximumBytes) {
        return summarizeWindowHierarchy(file.readText(Charsets.UTF_8), maximumCharacters)
    }
    val marker = "\n<... hierarchy middle omitted to bound diagnostic memory ...>\n"
    val contentBytes = (maximumBytes - marker.toByteArray(Charsets.UTF_8).size).toInt()
    require(contentBytes > 0) { "Hierarchy summary limit is too small." }
    val headBytes = contentBytes / 2
    val tailBytes = contentBytes - headBytes
    val head = readRange(file, 0L, headBytes)
    val tail = readRange(file, (length - tailBytes).coerceAtLeast(0L), tailBytes)
    return summarizeWindowHierarchy(head + marker + tail, maximumCharacters)
}

private fun readUtf8Range(file: File, offset: Long, byteCount: Int): String =
    RandomAccessFile(file, "r").use { source ->
        source.seek(offset)
        val bytes = ByteArray(byteCount)
        source.readFully(bytes)
        String(bytes, Charsets.UTF_8)
    }

/** Remove revealed password-vault values before hierarchy text can enter JUnit artifacts. */
internal fun redactSensitiveHierarchyText(hierarchy: String): String {
    val revealedPassword = Regex("""((?:text|content-desc)\s*=\s*"Пароль:\s*)[^"]*(")""")
    return revealedPassword.replace(hierarchy) { match ->
        "${match.groupValues[1]}[REDACTED]${match.groupValues[2]}"
    }
}

/** Keep both the start and end of large UI hierarchies; screen identity often appears near the tail. */
internal fun summarizeWindowHierarchy(hierarchy: String, maximumCharacters: Int = 12_000): String {
    require(maximumCharacters > 0) { "Hierarchy summary limit must be positive." }
    if (hierarchy.length <= maximumCharacters) return hierarchy
    val marker = "\n<... hierarchy truncated; showing first and last portions ...>\n"
    require(maximumCharacters > marker.length) { "Hierarchy summary limit is too small." }
    val contentCharacters = maximumCharacters - marker.length
    val headCharacters = contentCharacters / 2
    val tailCharacters = contentCharacters - headCharacters
    return hierarchy.take(headCharacters) + marker + hierarchy.takeLast(tailCharacters)
}
