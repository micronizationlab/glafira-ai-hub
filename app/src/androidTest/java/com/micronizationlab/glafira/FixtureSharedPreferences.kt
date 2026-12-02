package com.micronizationlab.glafira

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.locks.ReentrantLock
import android.system.Os
import android.system.OsConstants
import java.util.UUID

private const val MAX_FIXTURE_PREFERENCE_ENTRIES = 10_000
private const val MAX_FIXTURE_STRING_SET_MEMBERS = 10_000

private fun verifyFixturePathAncestors(path: Path) {
    var current: Path? = path.toAbsolutePath().normalize().parent
    while (current != null) {
        if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            check(!Files.isSymbolicLink(current) &&
                Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
            ) { "Fixture preferences path contains a symlink or non-directory ancestor." }
        }
        current = current.parent
    }
}

internal fun fixturePreferenceFile(sharedPreferencesDirectory: File, name: String): File {
    require(name.isNotBlank() && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' }
    ) { "Fixture preference names must be one path component." }
    val root = sharedPreferencesDirectory.toPath().toAbsolutePath().normalize()
    verifyFixturePathAncestors(root.resolve("placeholder"))
    if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
        check(!Files.isSymbolicLink(root) && Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            "Fixture shared-preferences root is not a safe directory."
        }
    }
    val result = root.resolve("$name.xml").normalize()
    check(result.parent == root) { "Fixture preference name escapes its isolated root." }
    return result.toFile()
}

/**
 * One crash-safe publication/recovery protocol for the Core and Portable instrumentation
 * suites. Both suites use the same owner marker, reservation name and staging-name format.
 */
internal object BackupFixtureDirectoryOwnership {
    fun ensureOwnedTestDirectory(
        parent: File,
        directoryName: String,
        ownerValue: String,
        reservationName: String,
        runId: String = UUID.randomUUID().toString()
    ): File {
        val directory = File(parent, directoryName)
        val reservation = File(parent, reservationName)
        // Do not sweep reservation-like names in a caller-owned parent directory.
        // A temp file is reclaimable only after its exact reservation and owner scope
        // have been verified; ambiguous leftovers are preserved for inspection.

        fun reservedStagingRecord(): Pair<String, String>? {
            val path = reservation.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
            check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)) {
                "Refusing to trust a non-file shared-container reservation."
            }
            val lines = reservation.readLines(Charsets.UTF_8)
            check((lines.size == 2 || lines.size == 3) && lines[0] == ownerValue) {
                "Shared-container reservation is malformed; preserve it for inspection."
            }
            val stagingName = lines[1]
            val state = lines.getOrNull(2) ?: "RESERVED"
            check(state in setOf("RESERVED", "OWNED", "CLEANUP")) {
                "Shared-container reservation has an unknown ownership state."
            }
            val prefix = ".$directoryName.staging-"
            val suffix = stagingName.removePrefix(prefix)
            check(stagingName.startsWith(prefix) && UUID.fromString(suffix).toString() == suffix) {
                "Shared-container reservation names an invalid staging path."
            }
            return stagingName to state
        }

        fun publishReservationState(stagingName: String, state: String) {
            check(state == "OWNED" || state == "CLEANUP")
            val temporary = File(parent, "$reservationName.${UUID.randomUUID()}.tmp")
            check(temporary.createNewFile()) { "Could not exclusively create shared-container state temp." }
            try {
                FileOutputStream(temporary, false).use { output ->
                    output.write("$ownerValue\n$stagingName\n$state".toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Files.move(
                    temporary.toPath(),
                    reservation.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                syncDirectory(parent)
            } finally {
                Files.deleteIfExists(temporary.toPath())
            }
        }

        if (Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(directory.toPath())
            ) { "Refusing to use a non-directory or symbolic-link shared test container." }
            val owner = File(directory, "directory.owner")
            check(Files.isRegularFile(owner.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(owner.toPath()) && owner.readText(Charsets.UTF_8) == ownerValue
            ) { "Refusing to sweep a shared test container without its ownership marker." }
            val staleStagingRecord = reservedStagingRecord()
            if (staleStagingRecord != null) {
                val staleStagingName = staleStagingRecord.first
                val staleStaging = File(parent, staleStagingName)
                check(!Files.exists(staleStaging.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    "Both final and staging shared test containers exist; preserve both for inspection."
                }
                check(Files.deleteIfExists(reservation.toPath()))
                syncDirectory(parent)
            }
            return directory
        }

        val abandonedStagingRecord = reservedStagingRecord()
        if (abandonedStagingRecord != null) {
            val abandonedStagingName = abandonedStagingRecord.first
            val reservationState = abandonedStagingRecord.second
            val abandonedStaging = File(parent, abandonedStagingName)
            val abandonedPath = abandonedStaging.toPath()
            if (Files.exists(abandonedPath, LinkOption.NOFOLLOW_LINKS)) {
                check(Files.isDirectory(abandonedPath, LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(abandonedPath)
                ) { "Refusing to reclaim an unsafe interrupted shared-container staging path." }
                val stagingOwner = File(abandonedStaging, "directory.owner")
                val ownerMarkerMatches = Files.isRegularFile(stagingOwner.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(stagingOwner.toPath()) &&
                    stagingOwner.readText(Charsets.UTF_8) == ownerValue
                check(ownerMarkerMatches || reservationState == "CLEANUP") {
                    "Preserving ambiguous staging directory without durable post-mkdir ownership evidence."
                }
                if (reservationState != "CLEANUP") {
                    check(ownerMarkerMatches) { "Only an owned staging directory can enter cleanup." }
                    publishReservationState(abandonedStagingName, "CLEANUP")
                }
                deleteTreeWithoutFollowingLinks(abandonedPath)
                syncDirectory(parent)
            }
            check(Files.deleteIfExists(reservation.toPath()))
            syncDirectory(parent)
        }

        val stagingName = ".$directoryName.staging-$runId"
        val staging = File(parent, stagingName)
        val reservationTemporary = File(parent, "$reservationName.${UUID.randomUUID()}.tmp")
        check(reservationTemporary.createNewFile()) { "Could not exclusively create shared-container reservation temp." }
        try {
            FileOutputStream(reservationTemporary, false).use { output ->
                output.write("$ownerValue\n$stagingName".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            check(reservationTemporary.renameTo(reservation)) { "Could not publish shared-container reservation." }
            syncDirectory(parent)
        } catch (error: Throwable) {
            if (reservationTemporary.exists()) reservationTemporary.delete()
            throw error
        }

        if (!staging.mkdir()) {
            // The path may have existed before this invocation. Remove only our durable
            // reservation and preserve the ambiguous directory for inspection.
            check(Files.deleteIfExists(reservation.toPath())) {
                "Could not clear the reservation after exclusive staging creation failed."
            }
            syncDirectory(parent)
            error("Could not exclusively create shared-container staging directory.")
        }
        val owner = File(staging, "directory.owner")
        check(owner.createNewFile()) { "Could not exclusively create shared-container owner marker." }
        FileOutputStream(owner, false).use { output ->
            output.write(ownerValue.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        syncDirectory(staging)
        publishReservationState(stagingName, "OWNED")
        check(staging.renameTo(directory)) { "Could not atomically publish shared test container." }
        syncDirectory(parent)
        check(Files.deleteIfExists(reservation.toPath())) { "Could not clear published shared-container reservation." }
        syncDirectory(parent)
        return directory
    }

    fun deleteTreeWithoutFollowingLinks(root: Path) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
        check(!Files.isSymbolicLink(root) && Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            "Refusing to traverse a missing, non-directory or symbolic-link fixture root."
        }
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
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

    private fun syncDirectory(directory: File) {
        val descriptor = Os.open(
            directory.absolutePath,
            OsConstants.O_RDONLY or OsConstants.O_DIRECTORY,
            0
        )
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }
}

/**
 * Fixture-local SharedPreferences for instrumentation contexts. The backing file lives under
 * the fixture root, never in the installed application's shared_prefs directory.
 */
internal class FixtureSharedPreferences(
    private val file: File,
    private val syncDirectoryOverride: ((File) -> Unit)? = null
) : SharedPreferences {
    private val lock = Any()
    private val values = linkedMapOf<String, Any>()
    private val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    private object RemovedValue

    init {
        verifyFixturePathAncestors(file.toPath())
        val parent = checkNotNull(file.parentFile) { "Fixture preferences file has no parent directory." }
        if (!parent.exists()) {
            check(parent.mkdirs()) { "Could not create fixture preferences directory." }
            parent.parentFile?.let(::syncDirectory)
            syncDirectory(parent)
        } else {
            check(parent.isDirectory && !Files.isSymbolicLink(parent.toPath())) {
                "Fixture preferences parent is not a safe directory."
            }
        }
        recoverInterruptedPublication(parent)
        loadSnapshot()
    }

    private fun syncDirectory(directory: File) {
        syncDirectoryOverride?.let {
            it(directory)
            return
        }
        syncDirectoryOnDisk(directory)
    }

    private fun syncDirectoryOnDisk(directory: File) {
        val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY or OsConstants.O_DIRECTORY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    private fun loadSnapshot() {
        verifyFixturePathAncestors(file.toPath())
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(file.toPath())
        ) { "Fixture preferences snapshot is not a regular file." }
        DataInputStream(FileInputStream(file)).use { input ->
            check(input.readInt() == 0x474C4650) { "Fixture preferences snapshot has an invalid header." }
            val count = input.readInt()
            check(count in 0..MAX_FIXTURE_PREFERENCE_ENTRIES) { "Fixture preferences snapshot has an invalid entry count." }
            repeat(count) {
                val key = input.readUTF()
                check(!values.containsKey(key)) { "Fixture preferences snapshot contains a duplicate key." }
                val value: Any = when (input.readUnsignedByte()) {
                    1 -> input.readUTF()
                    2 -> input.readBoolean()
                    3 -> input.readInt()
                    4 -> input.readLong()
                    5 -> input.readFloat()
                    6 -> {
                        val size = input.readInt()
                        check(size in 0..MAX_FIXTURE_STRING_SET_MEMBERS) { "Fixture preferences string set has an invalid size." }
                        buildSet { repeat(size) { add(input.readUTF()) } }
                    }
                    else -> error("Fixture preferences snapshot contains an unknown value type.")
                }
                values[key] = value
            }
            check(input.read() == -1) { "Fixture preferences snapshot has trailing bytes." }
        }
    }

    override fun getAll(): MutableMap<String, *> = synchronized(lock) {
        values.mapValuesTo(linkedMapOf()) { (_, value) ->
            if (value is Set<*>) value.toSet() else value
        }
    }

    override fun getString(key: String, defValue: String?): String? =
        synchronized(lock) { values[key] as? String ?: defValue }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(lock) {
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues?.toMutableSet()
        }

    override fun getInt(key: String, defValue: Int): Int =
        synchronized(lock) { values[key] as? Int ?: defValue }

    override fun getLong(key: String, defValue: Long): Long =
        synchronized(lock) { values[key] as? Long ?: defValue }

    override fun getFloat(key: String, defValue: Float): Float =
        synchronized(lock) { values[key] as? Float ?: defValue }

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        synchronized(lock) { values[key] as? Boolean ?: defValue }

    override fun contains(key: String): Boolean = synchronized(lock) { values.containsKey(key) }

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        synchronized(lock) { listeners += listener }
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        synchronized(lock) { listeners -= listener }
    }

    private fun transactionFile(parent: File): File = File(parent, ".${file.name}.transaction")
    private fun backupFile(parent: File): File = File(parent, ".${file.name}.previous")

    private fun publishTransactionRecord(parent: File, state: String, previousExists: Boolean) {
        check(state == "PREPARED" || state == "PUBLISHED")
        val journal = transactionFile(parent)
        val temporary = File(parent, ".${journal.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write("$state\n${if (previousExists) "PRESENT" else "ABSENT"}".toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(temporary.toPath(), journal.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectoryOnDisk(parent)
        } finally {
            Files.deleteIfExists(temporary.toPath())
        }
    }

    /** Recover a publication interrupted between the durable PREPARED and PUBLISHED records. */
    private fun recoverInterruptedPublication(parent: File) {
        val journal = transactionFile(parent)
        val backup = backupFile(parent)
        if (!Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            // A crash may occur after the rollback copy is synced but before PREPARED is
            // published. The live snapshot is still authoritative in that state.
            if (Files.exists(backup.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                check(Files.isRegularFile(backup.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(backup.toPath())) {
                    "Unjournaled fixture preferences backup is not a regular file."
                }
                check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(file.toPath())) {
                    "Cannot discard an unjournaled backup without an intact live snapshot."
                }
                check(Files.deleteIfExists(backup.toPath()))
                syncDirectoryOnDisk(parent)
            }
            return
        }
        check(Files.isRegularFile(journal.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(journal.toPath())) {
            "Fixture preferences transaction record is not a regular file."
        }
        val fields = journal.readLines(Charsets.UTF_8)
        check(fields.size == 2 && fields[0] in setOf("PREPARED", "PUBLISHED") &&
            fields[1] in setOf("PRESENT", "ABSENT")) {
            "Fixture preferences transaction record is malformed."
        }
        if (fields[0] == "PREPARED") {
            if (fields[1] == "PRESENT") {
                check(Files.isRegularFile(backup.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(backup.toPath())) {
                    "Previous fixture preferences snapshot is missing during transaction recovery."
                }
                val recoveryCopy = File(parent, ".${file.name}.recovery-${UUID.randomUUID()}.tmp")
                try {
                    FileInputStream(backup).use { input ->
                        FileOutputStream(recoveryCopy, false).use { output ->
                            input.copyTo(output)
                            output.fd.sync()
                        }
                    }
                    Files.move(recoveryCopy.toPath(), file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    syncDirectoryOnDisk(parent)
                } finally {
                    Files.deleteIfExists(recoveryCopy.toPath())
                }
            } else {
                check(!Files.exists(backup.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    "Unexpected rollback copy exists for a transaction with no previous snapshot."
                }
                Files.deleteIfExists(file.toPath())
                syncDirectoryOnDisk(parent)
            }
            // PREPARED means rollback is authoritative: remove the journal first,
            // then reclaim its backup. A leftover backup is safely recognized on reopen.
            check(Files.deleteIfExists(journal.toPath()) || !Files.exists(journal.toPath())) {
                "Could not clear recovered fixture preferences transaction."
            }
            syncDirectoryOnDisk(parent)
            if (fields[1] == "PRESENT") {
                Files.deleteIfExists(backup.toPath())
                syncDirectoryOnDisk(parent)
            }
        } else {
            // PUBLISHED is committed, but retain its journal until backup deletion is
            // complete and durable so a failed cleanup remains retryable.
            if (fields[1] == "PRESENT") {
                Files.deleteIfExists(backup.toPath())
                syncDirectoryOnDisk(parent)
            }
            check(Files.deleteIfExists(journal.toPath()) || !Files.exists(journal.toPath())) {
                "Could not clear recovered fixture preferences transaction."
            }
            syncDirectoryOnDisk(parent)
        }
    }

    private fun persistSnapshot(snapshot: Map<String, Any>): Boolean {
        if (snapshot.size > MAX_FIXTURE_PREFERENCE_ENTRIES ||
            snapshot.values.any { value ->
                value is Set<*> && (value.size > MAX_FIXTURE_STRING_SET_MEMBERS || value.any { it !is String })
            }
        ) return false
        val parent = file.parentFile ?: return false
        val temporary = File(parent, ".${file.name}.${UUID.randomUUID()}.tmp")
        val backup = backupFile(parent)
        val journal = transactionFile(parent)
        var transactionPrepared = false
        var publicationConfirmed = false
        var previousSnapshotExists = false
        return try {
            verifyFixturePathAncestors(file.toPath())
            check(parent.isDirectory && !Files.isSymbolicLink(parent.toPath())) {
                "Fixture preferences directory is not a safe directory."
            }
            // A prior commit may have crossed its durable PUBLISHED commit point but
            // left cleanup pending. Finish that recovery before starting another write.
            // Always reconcile both journal and rollback-only leftovers before a new write.
            recoverInterruptedPublication(parent)
            check(!Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.exists(backup.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "An earlier fixture preferences transaction requires recovery."
            }
            val previousExists = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
            previousSnapshotExists = previousExists
            if (previousExists) {
                check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(file.toPath())) {
                    "Fixture preferences snapshot is not a regular file."
                }
                Files.copy(file.toPath(), backup.toPath())
                FileOutputStream(backup, true).use { it.fd.sync() }
            }
            // Persist the rollback image and its directory entry before publishing PREPARED.
            if (previousExists) syncDirectoryOnDisk(parent)
            publishTransactionRecord(parent, "PREPARED", previousExists)
            transactionPrepared = true

            FileOutputStream(temporary, false).use { stream ->
                val output = DataOutputStream(stream)
                output.writeInt(0x474C4650)
                output.writeInt(snapshot.size)
                snapshot.forEach { (key, value) ->
                    output.writeUTF(key)
                    when (value) {
                        is String -> { output.writeByte(1); output.writeUTF(value) }
                        is Boolean -> { output.writeByte(2); output.writeBoolean(value) }
                        is Int -> { output.writeByte(3); output.writeInt(value) }
                        is Long -> { output.writeByte(4); output.writeLong(value) }
                        is Float -> { output.writeByte(5); output.writeFloat(value) }
                        is Set<*> -> {
                            output.writeByte(6)
                            val strings = value.filterIsInstance<String>()
                            output.writeInt(strings.size)
                            strings.forEach(output::writeUTF)
                        }
                        else -> error("Unsupported fixture preference type: ${value.javaClass.name}")
                    }
                }
                output.flush()
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(parent)
            // PUBLISHED is the durable commit point: the replacement and journal
            // directory entries have both been synced. Cleanup is post-commit work.
            // A cleanup/fsync error must not report commit=false after readers can
            // already reopen the new snapshot; the next writer/reopen resumes cleanup.
            publishTransactionRecord(parent, "PUBLISHED", previousExists)
            publicationConfirmed = true
            runCatching {
                Files.deleteIfExists(backup.toPath())
                Files.deleteIfExists(journal.toPath())
                syncDirectory(parent)
            }
            true
        } catch (_: Exception) {
            if (transactionPrepared) {
                if (publicationConfirmed) {
                    // A failure after the durable commit point may only resume PUBLISHED cleanup.
                    runCatching { recoverInterruptedPublication(parent) }
                } else {
                    // PUBLISHED rename/sync did not complete: restore PREPARED before
                    // recovery so the prior snapshot is restored before commit() returns false.
                    runCatching {
                        publishTransactionRecord(parent, "PREPARED", previousSnapshotExists)
                        recoverInterruptedPublication(parent)
                    }
                }
            } else if (!Files.exists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                runCatching { Files.deleteIfExists(backup.toPath()) }
            }
            false
        } finally {
            runCatching { Files.deleteIfExists(temporary.toPath()) }
        }
    }

    private inner class Editor : SharedPreferences.Editor {
        private val updates = linkedMapOf<String, Any?>()
        private var clearFirst = false

        private fun mutate(block: () -> Unit): SharedPreferences.Editor {
            synchronized(lock) { block() }
            return this
        }

        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            mutate { updates[key] = value ?: RemovedValue }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            mutate { updates[key] = values?.toSet() ?: RemovedValue }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            mutate { updates[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            mutate { updates[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            mutate { updates[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            mutate { updates[key] = value }

        override fun remove(key: String): SharedPreferences.Editor =
            mutate { updates[key] = RemovedValue }

        override fun clear(): SharedPreferences.Editor = mutate { clearFirst = true }

        override fun commit(): Boolean {
            val notification = synchronized(lock) {
                val staged = values.toMutableMap()
                val changed = linkedSetOf<String>()
                if (clearFirst) {
                    changed += staged.keys
                    staged.clear()
                }
                updates.forEach { (key, value) ->
                    if (value === RemovedValue) {
                        if (staged.remove(key) != null) changed += key
                    } else if (staged[key] != value) {
                        staged[key] = value as Any
                        changed += key
                    }
                }
                // Keep writer limits identical to the reader limits. An oversized commit
                // must fail before replacing the last snapshot that can be reopened.
                if (staged.size > MAX_FIXTURE_PREFERENCE_ENTRIES ||
                    staged.values.any { value ->
                        value is Set<*> && (value.size > MAX_FIXTURE_STRING_SET_MEMBERS || value.any { it !is String })
                    }
                ) return@synchronized null
                // Persist a complete staged snapshot through a synced temp file and atomic
                // replacement before making the new values visible to fixture readers.
                if (!persistSnapshot(staged)) return@synchronized null
                values.clear()
                values.putAll(staged)
                // An Editor is reusable only for subsequent edits, never as a replay of its
                // already committed clear/update set.
                clearFirst = false
                updates.clear()
                listeners.toList() to changed.toList()
            } ?: return false

            val (listenersToNotify, changedKeys) = notification
            val notify = Runnable {
                listenersToNotify.forEach { listener ->
                    changedKeys.forEach { key ->
                        listener.onSharedPreferenceChanged(this@FixtureSharedPreferences, key)
                    }
                }
            }
            val mainLooper = Looper.getMainLooper()
            if (Looper.myLooper() == mainLooper) notify.run()
            else Handler(mainLooper).post(notify)
            return true
        }

        override fun apply() {
            commit()
        }
    }
}


/**
 * Serializes Core and Portable instrumentation fixtures across test classes and processes.
 * The process lock prevents OverlappingFileLockException; the file lock protects shared app
 * storage from independent instrumentation processes.
 */
internal object BackupFixtureLifetimeLock {
    private val processLock = ReentrantLock(true)

    fun acquire(noBackupFilesDir: File): AutoCloseable {
        processLock.lock()
        var file: RandomAccessFile? = null
        var fileLock: java.nio.channels.FileLock? = null
        try {
            val acquiredFile = RandomAccessFile(
                File(noBackupFilesDir, "glafira-backup-fixture-lifetime.lock"),
                "rw"
            )
            file = acquiredFile
            val acquiredLock = acquiredFile.channel.lock()
            fileLock = acquiredLock
            check(acquiredLock.isValid) { "Could not hold shared backup fixture lifetime lock." }
            return AutoCloseable {
                try {
                    acquiredLock.release()
                } finally {
                    try {
                        acquiredFile.close()
                    } finally {
                        processLock.unlock()
                    }
                }
            }
        } catch (error: Throwable) {
            try {
                fileLock?.release()
            } finally {
                try {
                    file?.close()
                } finally {
                    processLock.unlock()
                }
            }
            throw error
        }
    }
}
