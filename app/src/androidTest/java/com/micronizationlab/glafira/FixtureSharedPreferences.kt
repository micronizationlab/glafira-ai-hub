package com.micronizationlab.glafira

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantLock
import java.util.UUID

/**
 * Fixture-local SharedPreferences for instrumentation contexts. The backing file lives under
 * the fixture root, never in the installed application's shared_prefs directory.
 */
internal class FixtureSharedPreferences(private val file: File) : SharedPreferences {
    private val lock = Any()
    private val values = linkedMapOf<String, Any>()
    private val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    private object RemovedValue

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

    private fun persistSnapshot(snapshot: Map<String, Any>): Boolean {
        val parent = file.parentFile ?: return false
        val temporary = File(parent, ".${file.name}.${UUID.randomUUID()}.tmp")
        return try {
            check(parent.isDirectory || parent.mkdirs()) { "Could not create fixture preferences directory." }
            FileOutputStream(temporary, false).use { stream ->
                val output = DataOutputStream(stream)
                output.writeInt(0x474C4650) // GLFP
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
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            true
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            runCatching { Files.deleteIfExists(temporary.toPath()) }
        }
    }

    private inner class Editor : SharedPreferences.Editor {
        private val updates = linkedMapOf<String, Any?>()
        private var clearFirst = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { updates[key] = value ?: RemovedValue }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { updates[key] = values?.toSet() ?: RemovedValue }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            apply { updates[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            apply { updates[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            apply { updates[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { updates[key] = value }

        override fun remove(key: String): SharedPreferences.Editor =
            apply { updates[key] = RemovedValue }

        override fun clear(): SharedPreferences.Editor = apply { clearFirst = true }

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
