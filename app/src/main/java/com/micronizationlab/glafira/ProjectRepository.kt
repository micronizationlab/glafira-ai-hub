package com.micronizationlab.glafira

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Persistence boundary for project metadata.
 * UI and project-management code can keep using the compatibility functions
 * while storage moves from JSON files to Room in a later migration.
 */
interface ProjectRepository {
    fun loadProjects(): List<Project>
    fun saveProjects(projects: List<Project>)
}

class JsonProjectRepository(context: Context) : ProjectRepository {
    private val projectsFile = File(context.filesDir, "projects.json")
    private val atomicProjectsFile = AtomicFile(projectsFile)

    override fun saveProjects(projects: List<Project>) {
        val jsonArray = JSONArray()
        projects.forEach { project ->
            jsonArray.put(JSONObject().apply {
                put("id", project.id)
                put("name", project.name)
            })
        }

        val bytes = jsonArray.toString().toByteArray(Charsets.UTF_8)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomicProjectsFile.startWrite()
            stream.write(bytes)
            atomicProjectsFile.finishWrite(stream)
        } catch (error: IOException) {
            if (stream != null) atomicProjectsFile.failWrite(stream)
            throw error
        }
    }

    override fun loadProjects(): List<Project> {
        if (!projectsFile.exists()) return createDefaultProjects()

        return try {
            val jsonArray = JSONArray(atomicProjectsFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
            buildList {
                for (index in 0 until jsonArray.length()) {
                    val item = jsonArray.getJSONObject(index)
                    val id = item.getString("id").trim()
                    val name = item.getString("name").trim()
                    if (id.isEmpty() || name.isEmpty()) {
                        throw IllegalArgumentException("Project id and name must not be blank")
                    }
                    add(Project(id, name))
                }
            }
        } catch (_: Exception) {
            // Preserve unreadable/corrupt data for recovery; never overwrite it
            // with a default project during a read operation.
            emptyList()
        }
    }

    private fun createDefaultProjects(): List<Project> {
        val defaults = listOf(Project("default", "Личное"))
        saveProjects(defaults)
        return defaults
    }
}
