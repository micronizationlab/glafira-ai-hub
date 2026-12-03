package com.micronizationlab.glafira

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.text.DecimalFormat
import java.util.UUID

object IncomingFileHelper {
    private const val MAX_IMPORT_BYTES = 50L * 1024L * 1024L
    private const val COPY_BUFFER_BYTES = 8 * 1024

    fun importSharedFile(context: Context, intent: Intent): Msg? {
        if (intent.action != Intent.ACTION_SEND) return null
        @Suppress("DEPRECATION")
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ?: intent.clipData?.getItemAt(0)?.uri
            ?: return null

        var destination: File? = null
        return try {
            val displayName = queryName(context, uri)
                .ifBlank { "received_file" }
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[\\p{Cc}/\\\\]"), "_")
                .take(120)
                .ifBlank { "received_file" }
            val safeName = displayName.replace(Regex("[^A-Za-z0-9А-Яа-я._ -]"), "_")
                .ifBlank { "received_file" }
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val directory = File(context.filesDir, "chat_attachments")
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
                throw IllegalStateException("Unable to create attachment directory")
            }
            if (!directory.isDirectory) throw IllegalStateException("Attachment path is not a directory")

            val reportedSize = querySize(context, uri)
            if (reportedSize != null && reportedSize > MAX_IMPORT_BYTES) {
                throw IllegalArgumentException("Attachment exceeds the 50 MiB limit")
            }

            val outputFile = File(directory, "${UUID.randomUUID()}_${safeName}")
            destination = outputFile
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Unable to open shared attachment")
            var copied = 0L
            input.use { source ->
                outputFile.outputStream().buffered().use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > MAX_IMPORT_BYTES) {
                            throw IllegalArgumentException("Attachment exceeds the 50 MiB limit")
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }

            Msg(
                text = "Получен файл",
                isUser = true,
                time = "",
                attachmentPath = outputFile.absolutePath,
                attachmentName = displayName,
                attachmentMime = mime,
                attachmentSize = copied
            )
        } catch (_: Exception) {
            destination?.delete()
            null
        }
    }

    private fun queryName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) { "" }
    }

    private fun querySize(context: Context, uri: Uri): Long? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) null
                else {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index).takeIf { it >= 0L }
                }
            }
        } catch (_: Exception) { null }
    }

    fun openFile(context: Context, path: String, mime: String) {
        try {
            val file = File(path)
            if (!file.exists()) return
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(view, "Открыть файл"))
        } catch (_: Exception) {
            ToastHelper.short(context, "Не удалось открыть файл")
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes Б"
        val kb = bytes / 1024.0
        if (kb < 1024) return "${DecimalFormat("0.#").format(kb)} КБ"
        return "${DecimalFormat("0.#").format(kb / 1024)} МБ"
    }
}
