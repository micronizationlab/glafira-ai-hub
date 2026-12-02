package com.micronizationlab.glafira

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupVerification(
    val createdAt: String,
    val fileCount: Int,
    val totalBytes: Long
)

object BackupArchive {
    private val MAGIC = byteArrayOf(71, 76, 65, 70, 73, 82, 65, 66) // GLAFIRAB
    private const val FORMAT_VERSION = 1
    private const val LOCAL_ONLY_PASSWORD_VAULT_FILE = "password_vault.enc"
    private const val KDF_ITERATIONS = 310_000
    private const val MAX_KDF_ITERATIONS = 1_000_000
    private const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
    private const val MAX_FILES = 20_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val RESTORE_TEMP_REGISTRY = ".glafira-restore-temp-registry.json"
    private const val RESTORE_TEMP_REGISTRY_FORMAT = 1
    private const val MAX_RESTORE_TEMP_REGISTRY_BYTES = 1 * 1024 * 1024

    fun create(context: Context, passphrase: CharArray): File {
        require(passphrase.size >= 12) { "Пароль резервной копии должен содержать не менее 12 символов." }
        val sourceFiles = collectFiles(context.filesDir)
        val totalBytes = sourceFiles.sumOf { it.length() }
        require(totalBytes <= MAX_ARCHIVE_BYTES) { "Размер данных превышает допустимый размер резервной копии." }

        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val key = deriveKey(passphrase, salt, KDF_ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)))
        }
        val iv = cipher.iv
        val output = File(context.cacheDir, "glafira-backup-${System.currentTimeMillis()}.glb")

        val manifest = JSONObject().apply {
            put("format", "GLAFIRA_BACKUP")
            put("version", FORMAT_VERSION)
            put("createdAt", java.time.Instant.now().toString())
            put("appId", context.packageName)
            put("fileCount", sourceFiles.size)
            put("totalBytes", totalBytes)
            put("excluded", JSONArray().put("API keys").put("OAuth tokens").put("device-bound Android Keystore keys"))
            put("safePreferences", collectSafePreferences(context))
            put("files", JSONArray().apply {
                sourceFiles.forEach { file ->
                    put(JSONObject().apply {
                        put("path", file.relativeTo(context.filesDir).invariantSeparatorsPath)
                        put("size", file.length())
                        put("sha256", sha256(file))
                    })
                }
            })
        }

        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(output))).use { header ->
                header.write(MAGIC)
                header.writeInt(FORMAT_VERSION)
                header.writeInt(KDF_ITERATIONS)
                header.writeInt(salt.size)
                header.write(salt)
                header.writeInt(iv.size)
                header.write(iv)
                val encrypted = CipherOutputStream(header, cipher)
                ZipOutputStream(BufferedOutputStream(encrypted)).use { zip ->
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    sourceFiles.forEach { file ->
                        val relative = file.relativeTo(context.filesDir).invariantSeparatorsPath
                        zip.putNextEntry(ZipEntry("data/$relative"))
                        FileInputStream(file).use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            verify(context, output, passphrase)
            return output
        } catch (error: Exception) {
            output.delete()
            throw error
        }
    }

    fun verify(context: Context, file: File, passphrase: CharArray): BackupVerification {
        val extracted = decryptToStaging(context, file, passphrase)
        try {
            require(extracted.appId == context.packageName) {
                "Резервная копия создана для другого приложения."
            }
            return extracted.verification
        } finally {
            extracted.directory.deleteRecursively()
        }
    }

    /** Verifies the authenticated archive contains a required relative data path. */
    fun verifyContains(context: Context, file: File, passphrase: CharArray, relativePath: String): BackupVerification {
        require(relativePath.isNotBlank() && !relativePath.startsWith("/") &&
            relativePath.split("/").none { it == ".." || it.isBlank() }) {
            "Недопустимый путь обязательного файла архива."
        }
        val extracted = decryptToStaging(context, file, passphrase)
        try {
            require(extracted.appId == context.packageName) {
                "Резервная копия создана для другого приложения."
            }
            require(extracted.files.any { it.relativePath == relativePath }) {
                "Архив не содержит обязательную базу GLAFIRA Core."
            }
            return extracted.verification
        } finally {
            extracted.directory.deleteRecursively()
        }
    }

    internal fun validatePortableSnapshotEntries(relativePaths: Collection<String>, requiredPath: String) {
        require(requiredPath.isNotBlank() && !requiredPath.startsWith("/") &&
            requiredPath.split("/").none { it == ".." || it.isBlank() }
        ) { "Недопустимый путь переносимого снимка Core." }
        val reservedDirectory = requiredPath.substringBeforeLast('/')
        val reservedEntries = relativePaths.filter {
            it == reservedDirectory || it.startsWith("$reservedDirectory/")
        }
        // Absence is reported by withVerifiedPortableSnapshot as a missing Core
        // snapshot, not mislabeled as an unexpected sibling in the reserved directory.
        if (reservedEntries.isEmpty()) return
        require(reservedEntries.size == 1 && reservedEntries.single() == requiredPath) {
            "Архив содержит посторонние данные в зарезервированном каталоге переносимого снимка Core."
        }
    }

    internal fun <T> withVerifiedPortableSnapshot(
        context: Context,
        file: File,
        passphrase: CharArray,
        relativePath: String,
        block: (File, BackupVerification) -> T
    ): T {
        require(relativePath.isNotBlank() && !relativePath.startsWith("/") &&
            relativePath.split("/").none { it == ".." || it.isBlank() })
        val extracted = decryptToStaging(context, file, passphrase)
        try {
            require(extracted.appId == context.packageName) { "Архив создан для другого приложения." }
            validatePortableSnapshotEntries(extracted.files.map { it.relativePath }, relativePath)
            val entry = requireNotNull(extracted.files.singleOrNull { it.relativePath == relativePath }) {
                "Архив не содержит переносимый снимок Core. Старые raw SQLite архивы требуют исходного устройства."
            }
            return block(entry.file, extracted.verification)
        } finally {
            extracted.directory.deleteRecursively()
        }
    }

    internal fun <T> withVerifiedEntry(context: Context, file: File, passphrase: CharArray,
        relativePath: String, block: (File, BackupVerification) -> T): T {
        require(relativePath.isNotBlank() && !relativePath.startsWith("/") &&
            relativePath.split("/").none { it == ".." || it.isBlank() })
        val extracted = decryptToStaging(context, file, passphrase)
        try {
            require(extracted.appId == context.packageName) { "Архив создан для другого приложения." }
            val entry = requireNotNull(extracted.files.singleOrNull { it.relativePath == relativePath }) {
                "Архив не содержит переносимый снимок Core. Старые raw SQLite архивы требуют исходного устройства."
            }
            return block(entry.file, extracted.verification)
        } finally { extracted.directory.deleteRecursively() }
    }

    internal fun copyBounded(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val single = input.read()
                if (single < 0) break
                require(++total <= MAX_ARCHIVE_BYTES) { "Архив слишком большой." }
                output.write(single)
                continue
            }
            total += count
            require(total <= MAX_ARCHIVE_BYTES) { "Архив слишком большой." }
            output.write(buffer, 0, count)
        }
    }

    fun restore(context: Context, file: File, passphrase: CharArray): BackupVerification {
        // Keep a verified snapshot of the current state so a partial restore can be rolled back.
        val safetySnapshot = create(context, passphrase)
        val extracted = try {
            decryptToStaging(context, file, passphrase)
        } catch (error: Exception) {
            safetySnapshot.delete()
            throw error
        }
        var safetySnapshotCanBeDeleted = true
        try {
            require(extracted.appId == context.packageName) {
                "Резервная копия создана для другого приложения."
            }
            applyStaged(context, extracted.files, extracted.safePreferences)
            return extracted.verification
        } catch (restoreError: Exception) {
            safetySnapshotCanBeDeleted = false
            try {
                // Remove only registered decrypted replacements before replaying the safety archive.
                cleanupRestoreReplacementTemps(context)
                val rollback = decryptToStaging(context, safetySnapshot, passphrase)
                try {
                    val safePaths = rollback.files.map { it.relativePath }.toSet()
                    extracted.files.map { it.relativePath }.filter { it !in safePaths }.forEach { relative ->
                        File(context.filesDir, relative).delete()
                    }
                    applyStaged(context, rollback.files, rollback.safePreferences)
                    safetySnapshotCanBeDeleted = true
                } finally {
                    rollback.directory.deleteRecursively()
                }
            } catch (rollbackError: Exception) {
                restoreError.addSuppressed(rollbackError)
                restoreError.addSuppressed(
                    IllegalStateException("Safety archive retained for manual recovery: ${safetySnapshot.absolutePath}")
                )
            }
            throw restoreError
        } finally {
            extracted.directory.deleteRecursively()
            if (safetySnapshotCanBeDeleted) safetySnapshot.delete()
        }
    }

    private fun applyStaged(context: Context, files: List<StagedFile>, safePreferences: JSONObject) {
        val targetRoot = context.filesDir.canonicalFile
        val restoredPaths = files.map { it.relativePath }.toSet()

        // Restore an exact snapshot: files created after the selected backup must not survive it.
        files.forEach { staged ->
            require(!isLocalOnlyProtectedPath(staged.relativePath)) {
                "Обычный архив не может заменять локальное хранилище паролей."
            }
            val target = File(targetRoot, staged.relativePath).canonicalFile
            require(target.path.startsWith(targetRoot.path + File.separator)) { "Недопустимый путь в архиве." }
            target.parentFile?.mkdirs()
            val replacement = File(target.parentFile, target.name + ".restore-tmp")
            val replacementRelative = replacement.relativeTo(targetRoot).invariantSeparatorsPath
            var replacementCreated = false
            var registryEntryCreated = false
            var primaryFailure: Exception? = null
            try {
                if (Files.exists(replacement.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Временный файл восстановления уже существует и не принадлежит текущей операции: $replacementRelative")
                }
                registerRestoreReplacementTemp(context, replacementRelative)
                registryEntryCreated = true
                FileOutputStream(
                    replacement,
                    false
                ).use { output ->
                    // Sync the exact archive-mutated file while its write handle is open;
                    // do not reopen unrelated files merely to force their contents.
                    replacementCreated = true
                    staged.file.inputStream().use { input -> input.copyTo(output) }
                    output.fd.sync()
                }
                if (target.exists() && !target.delete()) {
                    throw IllegalStateException("Не удалось заменить файл ${staged.relativePath}")
                }
                if (!replacement.renameTo(target)) {
                    throw IllegalStateException("Не удалось восстановить файл ${staged.relativePath}")
                }
                replacementCreated = false
                syncRestoreDirectory(checkNotNull(target.parentFile))
                unregisterRestoreReplacementTemp(context, replacementRelative)
                registryEntryCreated = false
            } catch (failure: Exception) {
                primaryFailure = failure
                throw failure
            } finally {
                if (replacementCreated && Files.exists(replacement.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.delete(replacement.toPath())
                        replacementCreated = false
                    } catch (cleanup: Exception) {
                        val primary = primaryFailure
                        if (primary != null) primary.addSuppressed(cleanup) else throw cleanup
                    }
                }
                if (registryEntryCreated && !replacementCreated) {
                    try {
                        val parent = replacement.parentFile
                        if (parent != null && Files.isDirectory(parent.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                            !Files.isSymbolicLink(parent.toPath())
                        ) {
                            syncRestoreDirectory(parent)
                        }
                        unregisterRestoreReplacementTemp(context, replacementRelative)
                    } catch (cleanup: Exception) {
                        val primary = primaryFailure
                        if (primary != null) primary.addSuppressed(cleanup) else throw cleanup
                    }
                }
            }
        }

        context.filesDir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".restore-tmp") && !it.name.endsWith(".tmp") }
            .forEach { existing ->
                val canonical = existing.canonicalFile
                require(canonical.path.startsWith(targetRoot.path + File.separator)) {
                    "Обнаружен файл вне каталога данных приложения."
                }
                val relative = canonical.relativeTo(targetRoot).invariantSeparatorsPath
                if (!isLocalOnlyProtectedPath(relative) && relative !in restoredPaths) {
                    if (!existing.delete()) {
                        throw IllegalStateException("Не удалось удалить файл, отсутствующий в выбранной резервной копии: $relative")
                    }
                    existing.parentFile?.let(::syncRestoreDirectory)
                }
            }

        restoreSafePreferences(context, safePreferences)
    }

    internal fun hasRestoreReplacementTemps(context: Context): Boolean =
        hasRestoreReplacementTemps(restoreTempRegistry(context))

    internal fun hasRestoreReplacementTemps(registryFile: File): Boolean {
        if (!Files.exists(registryFile.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
        // The durable registry is the sole ownership/recovery index. Do not walk filesDir
        // on every Bridge request or mistake ordinary archive paths ending in .restore-tmp
        // for an interrupted replacement.
        return try {
            readRestoreTempRegistry(registryFile).isNotEmpty()
        } catch (_: Exception) {
            true
        }
    }

    /** Diagnostic callers need the exact supplied registry and its inspection errors. */
    internal fun readRestoreTempRegistryForDiagnostics(registryFile: File): Set<String> =
        readRestoreTempRegistry(registryFile)

    /** Record the exact app-private replacement path before writing any decrypted bytes. */
    internal fun registerRestoreReplacementTemp(context: Context, relativePath: String) {
        require(relativePath.endsWith(".restore-tmp") && !relativePath.startsWith("/") &&
            relativePath.split('/').none { it.isBlank() || it == "." || it == ".." }) {
            "Invalid restore-owned temporary path."
        }
        val paths = readRestoreTempRegistry(context)
        paths += relativePath
        writeRestoreTempRegistry(context, paths)
    }

    private fun unregisterRestoreReplacementTemp(context: Context, relativePath: String) {
        val paths = readRestoreTempRegistry(context)
        if (paths.remove(relativePath)) writeRestoreTempRegistry(context, paths)
    }

    /** Remove only exact replacement paths registered by this restore; preserve all unknown siblings. */
    internal fun cleanupRestoreReplacementTemps(
        context: Context,
        syncDirectory: (File) -> Unit = ::syncRestoreDirectory
    ) {
        val registry = restoreTempRegistry(context)
        val rawRoot = context.filesDir.toPath().toAbsolutePath().normalize()
        if (Files.isSymbolicLink(rawRoot) ||
            !Files.isDirectory(rawRoot, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("Корневой каталог данных приложения заменён ссылкой или не является каталогом.")
        }
        val root = rawRoot
        val paths = readRestoreTempRegistry(context)
        paths.forEach { relative ->
            if (!relative.endsWith(".restore-tmp") || relative.startsWith("/") ||
                relative.split('/').any { it.isBlank() || it == "." || it == ".." }
            ) {
                throw IOException("Реестр восстановления содержит недопустимый путь.")
            }
            val target = root.resolve(relative).normalize()
            ensureNoSymlinkPathComponents(root, target)
            if (!target.startsWith(root) || target == root) {
                throw IOException("Путь временного файла восстановления выходит за каталог данных приложения.")
            }
            val targetAttributes = readAttributesOrNull(target)
            if (targetAttributes != null) {
                if (Files.isSymbolicLink(target) || !targetAttributes.isRegularFile) {
                    throw IOException("Зарегистрированный временный файл восстановления заменён ссылкой или каталогом: $relative")
                }
                Files.delete(target)
            }
            // Keep the registry entry until the parent directory deletion is durable.
            // Inspection errors must not be mistaken for a missing parent or file.
            val parent = target.parent
            if (parent != null) {
                val parentAttributes = readAttributesOrNull(parent)
                if (parentAttributes != null) {
                    if (Files.isSymbolicLink(parent) || !parentAttributes.isDirectory) {
                        throw IOException("Каталог временного файла восстановления небезопасен: $parent")
                    }
                    syncDirectory(parent.toFile())
                }
            }
        }
        // Publish an empty durable registry instead of unlinking the last recovery
        // indicator. If the parent fsync fails, the empty registry remains a retryable,
        // known-clean state; non-empty entries continue to gate Core.
        writeRestoreTempRegistry(context, emptySet())
        syncDirectory(context.noBackupFilesDir)
        if (readRestoreTempRegistry(context).isNotEmpty()) {
            throw IOException("Реестр временных файлов восстановления не очищен.")
        }
    }

    private fun readAttributesOrNull(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    } catch (error: Exception) {
        throw IOException("Не удалось проверить путь временного файла восстановления: $path", error)
    }

    private fun ensureNoSymlinkPathComponents(root: Path, target: Path) {
        val normalizedRoot = root.toAbsolutePath().normalize()
        val normalizedTarget = target.toAbsolutePath().normalize()
        if (!normalizedTarget.startsWith(normalizedRoot) || normalizedTarget == normalizedRoot) {
            throw IOException("Путь временного файла восстановления выходит за каталог данных приложения.")
        }
        var current = normalizedRoot
        for (component in normalizedRoot.relativize(normalizedTarget)) {
            current = current.resolve(component)
            if (Files.isSymbolicLink(current)) {
                throw IOException("Путь временного файла восстановления содержит символическую ссылку: " + current)
            }
            if (current != normalizedTarget && Files.exists(current, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Промежуточный компонент пути восстановления не является каталогом: " + current)
            }
        }
    }

    private fun restoreTempRegistry(context: Context): File =
        File(context.noBackupFilesDir, RESTORE_TEMP_REGISTRY)

    private fun readRestoreTempRegistry(context: Context): MutableSet<String> =
        readRestoreTempRegistry(restoreTempRegistry(context))

    private fun readRestoreTempRegistry(registry: File): MutableSet<String> {
        val path = registry.toPath()
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return linkedSetOf()
        } catch (error: Exception) {
            throw IOException("Не удалось проверить реестр временных файлов восстановления.", error)
        }
        if (attributes.isSymbolicLink || !attributes.isRegularFile) {
            throw IOException("Реестр временных файлов восстановления небезопасен.")
        }
        return try {
            val bytes = ByteArrayOutputStream()
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_RESTORE_TEMP_REGISTRY_BYTES) {
                        throw IOException("Реестр временных файлов восстановления превышает допустимый размер.")
                    }
                    bytes.write(buffer, 0, count)
                }
            }
            val json = JSONObject(String(bytes.toByteArray(), Charsets.UTF_8))
            if (json.optInt("format", -1) != RESTORE_TEMP_REGISTRY_FORMAT) {
                throw IOException("Неподдерживаемая версия реестра временных файлов восстановления.")
            }
            val array = json.optJSONArray("paths")
                ?: throw IOException("Реестр временных файлов восстановления повреждён.")
            linkedSetOf<String>().apply {
                for (index in 0 until array.length()) {
                    val value = array.optString(index, "")
                    if (value.isBlank() || !add(value)) {
                        throw IOException("Реестр временных файлов восстановления содержит повторный или пустой путь.")
                    }
                }
            }
        } catch (failure: Exception) {
            if (failure is IOException) throw failure
            throw IOException("Не удалось прочитать реестр временных файлов восстановления.", failure)
        }
    }

    private fun writeRestoreTempRegistry(context: Context, paths: Set<String>) {
        val registry = restoreTempRegistry(context)
        val parent = checkNotNull(registry.parentFile)
        if (Files.exists(registry.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            (Files.isSymbolicLink(registry.toPath()) ||
                !Files.isRegularFile(registry.toPath(), LinkOption.NOFOLLOW_LINKS))
        ) {
            throw IOException("Реестр временных файлов восстановления небезопасен.")
        }
        val json = JSONObject().put("format", RESTORE_TEMP_REGISTRY_FORMAT)
            .put("paths", JSONArray(paths.toList()))
        val temporary = File.createTempFile(".glafira-restore-registry-", ".tmp", parent)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(json.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                registry.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            syncRestoreDirectory(parent)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun syncRestoreDirectory(directory: File) {
        val descriptor = android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try {
            android.system.Os.fsync(descriptor)
        } finally {
            android.system.Os.close(descriptor)
        }
    }

    private data class StagedFile(val relativePath: String, val file: File)
    private data class StagedArchive(
        val directory: File,
        val files: List<StagedFile>,
        val verification: BackupVerification,
        val safePreferences: JSONObject,
        val appId: String
    )

    private fun decryptToStaging(context: Context, file: File, passphrase: CharArray): StagedArchive {
        require(file.exists() && file.length() > 0L) { "Файл резервной копии пуст или отсутствует." }
        require(file.length() <= MAX_ARCHIVE_BYTES) { "Файл резервной копии слишком большой." }
        // Decrypted staging data must stay in the app-private cache, never beside a
        // user-selected archive which may live in Downloads or shared storage.
        val staging = File(context.cacheDir, "glafira-restore-${java.util.UUID.randomUUID()}")
        check(staging.mkdir()) { "Не удалось создать защищённый каталог восстановления." }
        try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                val magic = ByteArray(MAGIC.size)
                input.readFully(magic)
                require(magic.contentEquals(MAGIC)) { "Это не архив GLAFIRA." }
                val version = input.readInt()
                require(version == FORMAT_VERSION) { "Версия архива не поддерживается: $version" }
                val iterations = input.readInt()
                require(iterations in 100_000..MAX_KDF_ITERATIONS) { "Некорректные параметры шифрования." }
                val saltLength = input.readInt()
                require(saltLength == SALT_BYTES) { "Некорректная соль архива." }
                val salt = ByteArray(saltLength)
                input.readFully(salt)
                val ivLength = input.readInt()
                require(ivLength == IV_BYTES) { "Некорректный IV архива." }
                val iv = ByteArray(ivLength)
                input.readFully(iv)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
                }
                val stagedFiles = mutableListOf<StagedFile>()
                var manifest: JSONObject? = null
                var totalBytes = 0L
                var entries = 0
                val archiveEntryNames = mutableSetOf<String>()
                val bufferedCipherInput = BufferedInputStream(CipherInputStream(input, cipher))
                try {
                    // ZipInputStream stops at the ZIP central-directory marker, which can be
                    // before the AES-GCM authentication tag. Keep the cipher stream open and
                    // drain it to EOF after ZIP parsing so Cipher.doFinal verifies that tag.
                    val zip = ZipInputStream(object : java.io.FilterInputStream(bufferedCipherInput) {
                        override fun close() {
                            // The cipher stream must remain open until the authenticated drain.
                        }
                    })
                    try {
                        var entry = zip.nextEntry
                        while (entry != null) {
                            require(!entry.isDirectory) { "Каталоги как отдельные записи не поддерживаются." }
                            entries++
                            require(entries <= MAX_FILES + 1) { "В архиве слишком много файлов." }
                            val name = entry.name
                            requireUniqueArchiveEntryName(archiveEntryNames, name)
                            validateArchiveEntryName(name)
                            if (name == "manifest.json") {
                                require(manifest == null) { "Повторный manifest в архиве." }
                                val bytes = zip.readBytesLimited(2L * 1024L * 1024L)
                                try {
                                    manifest = JSONObject(String(bytes, Charsets.UTF_8))
                                } finally {
                                    bytes.fill(0)
                                }
                            } else {
                                require(name.startsWith("data/")) { "Неизвестная запись в архиве." }
                                val relative = name.removePrefix("data/")
                                require(!isLocalOnlyProtectedPath(relative)) {
                                    "Обычный архив не может содержать локальное хранилище паролей."
                                }
                                val destination = File(staging, relative).canonicalFile
                                require(destination.path.startsWith(staging.canonicalPath + File.separator)) {
                                    "Недопустимый путь в архиве."
                                }
                                destination.parentFile?.mkdirs()
                                FileOutputStream(destination).use { out ->
                                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                    try {
                                        while (true) {
                                            val count = zip.read(buffer)
                                            if (count < 0) break
                                            totalBytes += count
                                            require(totalBytes <= MAX_ARCHIVE_BYTES) {
                                                "Распакованный архив превышает допустимый размер."
                                            }
                                            out.write(buffer, 0, count)
                                        }
                                    } finally {
                                        buffer.fill(0)
                                    }
                                }
                                stagedFiles.add(StagedFile(relative, destination))
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    } finally {
                        zip.close()
                    }

                    val authenticationDrain = ByteArray(DEFAULT_BUFFER_SIZE)
                    try {
                        while (bufferedCipherInput.read(authenticationDrain) >= 0) {
                            // Discard authenticated ZIP trailer bytes.
                        }
                    } finally {
                        authenticationDrain.fill(0)
                    }
                } finally {
                    bufferedCipherInput.close()
                }

                val parsed = requireNotNull(manifest) { "В архиве отсутствует manifest." }
                require(parsed.optString("format") == "GLAFIRA_BACKUP") { "Неверный формат manifest." }
                require(parsed.optInt("version") == FORMAT_VERSION) { "Версия manifest не поддерживается." }
                val archiveAppId = parsed.optString("appId")
                require(archiveAppId.isNotBlank()) { "В manifest отсутствует идентификатор приложения." }
                require(parsed.optInt("fileCount", -1) == stagedFiles.size) {
                    "Количество файлов не совпадает с заголовком manifest."
                }
                require(parsed.optLong("totalBytes", -1L) == totalBytes) {
                    "Общий размер файлов не совпадает с manifest."
                }
                val expected = parsed.getJSONArray("files")
                require(expected.length() == stagedFiles.size) { "Количество файлов не совпадает с manifest." }
                val stagedByPath = stagedFiles.associateBy { it.relativePath }
                require(stagedByPath.size == stagedFiles.size) {
                    "В архиве обнаружены повторяющиеся пути файлов."
                }
                val manifestPaths = mutableSetOf<String>()
                for (index in 0 until expected.length()) {
                    val item = expected.getJSONObject(index)
                    val relative = item.getString("path")
                    require(manifestPaths.add(relative)) { "В manifest обнаружен повторяющийся путь." }
                    val staged = stagedByPath[relative] ?: error("В архиве отсутствует файл $relative")
                    require(staged.file.length() == item.getLong("size")) { "Размер файла не совпадает: $relative" }
                    require(sha256(staged.file) == item.getString("sha256")) { "Контрольная сумма не совпадает: $relative" }
                }
                return StagedArchive(
                    staging,
                    stagedFiles,
                    BackupVerification(
                        parsed.optString("createdAt"),
                        stagedFiles.size,
                        totalBytes
                    ),
                    parsed.optJSONObject("safePreferences") ?: JSONObject(),
                    archiveAppId
                )
            }
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        }
    }

    private fun collectSafePreferences(context: Context): JSONObject = JSONObject().apply {
        context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE).all.forEach { (key, value) ->
            portablePreferenceValue(key, value)?.let { put(key, it) }
        }
    }

    private fun restoreSafePreferences(context: Context, values: JSONObject) {
        val preferences = context.getSharedPreferences("glafira_prefs", Context.MODE_PRIVATE)
        val editor = preferences.edit()
        preferences.all.keys.filter(::isSafePreferenceKey).forEach { editor.remove(it) }
        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (val value = portablePreferenceValue(key, values.opt(key))) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
            }
        }
        check(editor.commit()) { "Не удалось восстановить настройки приложения." }
    }

    /** One typed allowlist for both directions; a prefix must never include API-key slots. */
    internal fun portablePreferenceValue(key: String, value: Any?): Any? = when {
        key == "glafira_primary_provider" -> (value as? String)?.takeIf { candidate ->
            ProviderId.values().any { it.name == candidate }
        }
        isPeerProvidersKey(key) -> (value as? String)?.takeIf(::validPeerProviderSelection)
        isPeerEnabledKey(key) -> value as? Boolean
        modelProvider(key) != null -> (value as? String)?.takeIf(::validProviderModel)
        else -> null
    }

    private fun isSafePreferenceKey(key: String): Boolean =
        key == "glafira_primary_provider" || isPeerProvidersKey(key) ||
            isPeerEnabledKey(key) || modelProvider(key) != null

    private fun isPeerProvidersKey(key: String): Boolean =
        key == "peer_consultation_providers" || isProjectScopedKey(key, "peer_consultation_providers_")

    private fun isPeerEnabledKey(key: String): Boolean =
        key == "peer_consultation_enabled" || isProjectScopedKey(key, "peer_consultation_enabled_")

    private fun validPeerProviderSelection(value: String): Boolean {
        if (value.isEmpty()) return true
        val providerNames = ProviderId.values().map { it.name }.toSet()
        val selected = value.split(',')
        return selected.size <= providerNames.size &&
            selected.all { it in providerNames } &&
            selected.distinct().size == selected.size
    }

    private fun isProjectScopedKey(key: String, prefix: String): Boolean {
        if (!key.startsWith(prefix)) return false
        val projectId = key.removePrefix(prefix)
        return projectId.length in 1..128 &&
            projectId.all { it.isLetterOrDigit() || it in "-_." }
    }

    private fun modelProvider(key: String): ProviderId? =
        ProviderId.values().firstOrNull { key == "provider_model_${it.name}" }

    /** Reject unsafe and non-canonical ZIP paths before any file is staged. */
    internal fun validateArchiveEntryName(name: String) {
        require(!name.startsWith("/") && !name.contains("\\") &&
            name.split("/").none { it == "." || it == ".." || it.isBlank() }) {
            "Обнаружен небезопасный путь в архиве."
        }
    }

    /** Reject duplicate ZIP paths before staging; duplicate entries can otherwise shadow each other. */
    internal fun requireUniqueArchiveEntryName(names: MutableSet<String>, name: String) {
        require(names.add(name)) { "Повторная запись в архиве: $name" }
    }

    private fun isLocalOnlyProtectedPath(relativePath: String): Boolean =
        relativePath == LOCAL_ONLY_PASSWORD_VAULT_FILE

    private fun collectFiles(root: File): List<File> {
        val result = mutableListOf<File>()
        root.walkTopDown().forEach { file ->
            val relativePath = file.relativeTo(root).invariantSeparatorsPath
            if (file.isFile && !isLocalOnlyProtectedPath(relativePath) &&
                !file.name.startsWith("glafira-backup-") &&
                !file.name.endsWith(".restore-tmp") && !file.name.endsWith(".tmp")) {
                result.add(file)
            }
        }
        require(result.size <= MAX_FILES) { "Слишком много файлов для резервной копии." }
        return result.sortedBy { it.relativeTo(root).invariantSeparatorsPath }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return try {
                SecretKeySpec(bytes, "AES")
            } finally {
                bytes.fill(0)
            }
        } finally {
            spec.clearPassword()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun InputStream.readBytesLimited(limit: Long): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "Manifest слишком большой." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
