package com.micronizationlab.glafira

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * One process-wide submission order for pin reads/writes and chat clears.
 * Tasks are enqueued synchronously by UI actions, so work from a disposed screen
 * cannot overtake a later clear or a read from a reopened screen.
 */
internal object ChatStorageQueue {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "glafira-chat-storage").apply { isDaemon = true }
    }

    fun <T> submit(block: () -> T): Future<T> = executor.submit<T> { block() }
}

fun savePinned(context: Context, key: String, indices: Set<Int>) =
    GlafiraFileMaintenance.withExclusive {
        // A delayed save from a screen belonging to a deleted project must not
        // recreate that project's pin file after project cleanup has completed.
        val projectId = key.substringBefore('_')
        if (loadProjects(context).none { it.id == projectId }) return@withExclusive
        val file = File(context.filesDir, "pinned_$key.json")
        val arr = JSONArray()
        indices.forEach { arr.put(it) }
        file.writeText(arr.toString())
    }

fun loadPinned(context: Context, key: String): Set<Int> = GlafiraFileMaintenance.withExclusive {
    val file = File(context.filesDir, "pinned_$key.json")
    if (!file.exists()) return@withExclusive emptySet()
    try {
        val arr = JSONArray(file.readText())
        val set = mutableSetOf<Int>()
        for (i in 0 until arr.length()) set.add(arr.getInt(i))
        set
    } catch (e: Exception) {
        emptySet()
    }
}
