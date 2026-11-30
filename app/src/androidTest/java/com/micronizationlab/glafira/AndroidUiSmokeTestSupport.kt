package com.micronizationlab.glafira

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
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

private fun biometricSmokeSnapshotFile(context: Context) =
    File(context.noBackupFilesDir, "android-ui-smoke-biometric.snapshot")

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
}

/** Restore a snapshot left by a process-killed smoke test before starting another test. */
private const val LEGACY_UI_SMOKE_RECOVERY_PREFS = "glafira_ui_smoke_recovery"

internal fun recoverInterruptedBiometricPreference(context: Context) {
    val snapshot = biometricSmokeSnapshotFile(context)
    val temporary = File(snapshot.path + ".tmp")
    if (Files.isSymbolicLink(snapshot.toPath()) || Files.isSymbolicLink(temporary.toPath())) {
        error("Refusing to follow a biometric smoke snapshot symlink.")
    }
    // Migrate the previous SharedPreferences recovery record before reading/capturing a
    // new snapshot. A newer snapshot may have captured the already-disabled temporary
    // value, so the legacy original wins whenever its durable pending bit is still set.
    val legacy = context.getSharedPreferences(LEGACY_UI_SMOKE_RECOVERY_PREFS, Context.MODE_PRIVATE)
    if (legacy.getBoolean("pending", false)) {
        val originalPresent = legacy.getBoolean("original_biometric_present", true)
        val originalValue = legacy.getBoolean("original_biometric", false)
        val editor = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE).edit()
        if (originalPresent) editor.putBoolean("biometric_enabled", originalValue)
        else editor.remove("biometric_enabled")
        check(editor.commit()) {
            "Could not recover legacy biometric preference after interrupted smoke test."
        }
        check(legacy.edit().clear().commit()) {
            "Could not clear the legacy biometric recovery record after restoration."
        }
        // Clear a snapshot created from the legacy temporary value only after the
        // authoritative legacy restoration and its record clear have committed.
        if (Files.exists(snapshot.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(snapshot.delete()) { "Could not remove superseded biometric smoke snapshot." }
        }
        if (Files.exists(temporary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(temporary.delete()) { "Could not remove superseded biometric smoke snapshot temp." }
        }
        return
    }
    if (!snapshot.exists()) {
        if (temporary.exists()) {
            check(temporary.isFile && temporary.delete()) {
                "Could not remove an abandoned biometric smoke snapshot temp."
            }
        }
        return
    }
    check(Files.isRegularFile(snapshot.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        "Biometric smoke snapshot is not a regular file."
    }
    val editor = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE).edit()
    when (snapshot.readText()) {
        "absent" -> editor.remove("biometric_enabled")
        "present:true" -> editor.putBoolean("biometric_enabled", true)
        "present:false" -> editor.putBoolean("biometric_enabled", false)
        else -> error("Biometric smoke snapshot is malformed; refusing to overwrite the preference.")
    }
    check(editor.commit()) { "Could not recover biometric preference after interrupted smoke test." }
    check(snapshot.delete()) { "Could not remove recovered biometric smoke snapshot." }
    if (temporary.exists()) check(temporary.delete()) { "Could not remove stale biometric smoke snapshot temp." }
}

/** Remove the durable snapshot only after the in-memory preference has been restored. */
internal fun clearBiometricPreferenceSnapshot(context: Context) {
    val snapshot = biometricSmokeSnapshotFile(context)
    if (Files.isSymbolicLink(snapshot.toPath())) error("Refusing to delete a biometric smoke snapshot symlink.")
    check(!snapshot.exists() || snapshot.delete()) { "Could not remove biometric smoke snapshot." }
}

/** Preserve the primary test failure if restoring a fixture preference also fails. */
internal fun restorePreferencePreservingFailure(primaryFailure: Throwable?, restore: () -> Boolean) {
    val restoreFailure = runCatching {
        check(restore()) { "Could not restore preference after UI smoke test" }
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
 * Capture the current window hierarchy and startup-gate states for a failed home-screen
 * accessibility wait. This function does not wait for the workspace to appear.
 */
internal fun collectHomeScreenDiagnostics(
    device: UiDevice,
    context: Context,
    hierarchyFile: File,
    waitStatus: String = "not recorded",
    dumpHierarchy: (File) -> Unit = { device.dumpWindowHierarchy(it) }
): String {
    val captureFailure = runCatching { dumpHierarchy(hierarchyFile) }.exceptionOrNull()
    var hierarchyCleanupFailure: Throwable? = null
    val hierarchy = try {
        if (captureFailure != null) {
            "<dump failed: ${captureFailure.javaClass.simpleName}: ${captureFailure.message}>"
        } else {
            runCatching { readRedactedBoundedWindowHierarchy(hierarchyFile) }
                .getOrElse { "<read failed: ${it.javaClass.simpleName}: ${it.message}>" }
        }
    } finally {
        // Unique capture files prevent one failed wait from erasing another's hierarchy.
        hierarchyCleanupFailure = runCatching { eraseAndDelete(hierarchyFile) }.exceptionOrNull()
    }
    val recoveryState = runCatching { recoveryPendingForDiagnostics(context).toString() }
        .getOrElse { "error: ${it.javaClass.simpleName}: ${it.message}" }
    val biometricState = runCatching { isBiometricEnabled(context).toString() }
        .getOrElse { "error: ${it.javaClass.simpleName}: ${it.message}" }
    val hierarchyPath = "hierarchyPath=${hierarchyFile.absolutePath}"
    val cleanupStatus = hierarchyCleanupFailure?.let {
        "cleanup=error: ${it.javaClass.simpleName}: ${it.message}"
    } ?: "cleanup=complete"
    return "recovery=$recoveryState, biometric=$biometricState, wait=$waitStatus, $cleanupStatus, $hierarchyPath. Window hierarchy: $hierarchy"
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
    collectDiagnostics: (File, String) -> String = { hierarchyFile, waitStatus ->
        collectHomeScreenDiagnostics(device, context, hierarchyFile, waitStatus)
    }
) {
    val idleWait = runCatching(waitForIdle)
    val accessibilityWait = runCatching(waitForWorkspace)
    if (accessibilityWait.getOrNull() == true) return

    val idleStatus = idleWait.exceptionOrNull()?.let { "error: ${it.javaClass.simpleName}: ${it.message}" } ?: "completed"
    val accessibilityStatus = accessibilityWait.exceptionOrNull()?.let { "error: ${it.javaClass.simpleName}: ${it.message}" } ?: "timed out"
    val waitStatus = "idle=$idleStatus, accessibility=$accessibilityStatus"
    val hierarchyFile = File(context.cacheDir, "android-ui-smoke-window-hierarchy-${UUID.randomUUID()}.xml")
    val diagnosticsResult = runCatching {
        collectDiagnostics(hierarchyFile, waitStatus)
    }
    val diagnostics = diagnosticsResult.getOrElse {
        "diagnostics=error: ${it.javaClass.simpleName}: ${it.message}"
    }
    val idleFailure = idleWait.exceptionOrNull()
    val accessibilityFailure = accessibilityWait.exceptionOrNull()
    val cause = accessibilityFailure ?: idleFailure
    val failure = IllegalStateException("Home workspace did not become accessible. $diagnostics", cause)
    if (idleFailure != null && accessibilityFailure != null && idleFailure !== accessibilityFailure) {
        failure.addSuppressed(idleFailure)
    }
    diagnosticsResult.exceptionOrNull()?.let { diagnosticFailure ->
        if (diagnosticFailure !== cause) failure.addSuppressed(diagnosticFailure)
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
 * node metadata. Input is capped at [maximumInputBytes] and intentionally materialized in a
 * bounded byte buffer before UTF-8 decoding; the parser then retains only bounded head/tail
 * output. This is bounded buffering, not a streaming/no-copy reader.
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
