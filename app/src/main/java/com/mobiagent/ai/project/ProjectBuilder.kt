package com.mobiagent.ai.project

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ProjectBuildStatus(
    val projectName: String,
    val fileCount: Int,
    val lastBuild: String? = null,
    val lastTest: String? = null,
    val lastResult: String? = null
)

data class ProjectImportResult(
    val success: Boolean,
    val imported: Int = 0,
    val skippedExisting: Int = 0,
    val requiresOverwriteConfirmation: Boolean = false,
    val error: String? = null
)

/** Pure filename/path validation shared by workspace writes and ZIP import. */
object ProjectPaths {
    private val allowedPattern = Regex("^[A-Za-z0-9._\\-/]+$")

    fun normalize(raw: String): String? {
        val path = raw.trim().replace('\\', '/')
        if (path.isEmpty() || path.length > 240) return null
        if (path.startsWith("/") || path.contains("..") || path.contains('\u0000')) return null
        if (!allowedPattern.matches(path)) return null
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        if (segments.size > 12) return null
        val normalized = segments.joinToString("/")
        val lower = normalized.lowercase()
        if (lower.startsWith(".git/") || lower == ".git" || segments.any { it.equals("__MACOSX", true) }) return null
        return normalized
    }
}

/** Safe ZIP reading/writing with strict size, entry count and path-traversal limits. */
object ProjectArchive {
    const val MAX_ENTRIES = 500
    const val MAX_TOTAL_BYTES = 15L * 1024 * 1024
    const val MAX_FILE_BYTES = 2 * 1024 * 1024

    data class ReadResult(
        val entries: List<Pair<String, String>> = emptyList(),
        val error: String? = null
    )

    fun write(files: List<ProjectFile>, output: OutputStream): String? {
        return try {
            ZipOutputStream(BufferedOutputStream(output)).use { zos ->
                var total = 0L
                for (file in files) {
                    val safePath = ProjectPaths.normalize(file.path)
                        ?: return "Refusing to export unsafe path '${file.path}'."
                    val bytes = file.content.toByteArray(Charsets.UTF_8)
                    total += bytes.size
                    if (total > MAX_TOTAL_BYTES) return "Project is too large to export (max 15 MB)."
                    zos.putNextEntry(ZipEntry(safePath))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
            null
        } catch (e: Exception) {
            "Could not create project ZIP (${e.javaClass.simpleName})."
        }
    }

    fun read(input: InputStream): ReadResult {
        val entries = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        var total = 0L
        return try {
            ZipInputStream(BufferedInputStream(input)).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    if (entries.size >= MAX_ENTRIES) {
                        return ReadResult(error = "ZIP contains too many entries (max $MAX_ENTRIES).")
                    }
                    if (!entry.isDirectory) {
                        val rawName = entry.name
                        val safePath = ProjectPaths.normalize(rawName)
                            ?: return ReadResult(error = "ZIP contains an unsafe or unsupported path: $rawName")
                        if (!seen.add(safePath)) {
                            return ReadResult(error = "ZIP contains duplicate path: $safePath")
                        }
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var fileBytes = 0
                        while (true) {
                            val read = zis.read(buf)
                            if (read <= 0) break
                            fileBytes += read
                            total += read
                            if (fileBytes > MAX_FILE_BYTES) {
                                return ReadResult(error = "ZIP entry is too large: $safePath")
                            }
                            if (total > MAX_TOTAL_BYTES) {
                                return ReadResult(error = "ZIP expands beyond the 15 MB import limit.")
                            }
                            out.write(buf, 0, read)
                        }
                        val bytes = out.toByteArray()
                        if (bytes.any { it == 0.toByte() }) {
                            return ReadResult(error = "Binary file is not supported in text project import: $safePath")
                        }
                        entries += safePath to String(bytes, Charsets.UTF_8)
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            if (entries.isEmpty()) ReadResult(error = "ZIP contains no importable files.")
            else ReadResult(entries = entries)
        } catch (e: Exception) {
            ReadResult(error = "Malformed or unreadable ZIP (${e.javaClass.simpleName}).")
        }
    }
}

/**
 * Real project workspace: transactional suspend file management, validated ZIP export/import via
 * Storage Access Framework, and honest status tracking. Heavy compilation stays on CI/cloud.
 */
class ProjectBuilder(
    private val context: Context,
    private val repository: ProjectRepository
) {
    suspend fun createFile(path: String, content: String): Boolean = withContext(Dispatchers.IO) {
        val safePath = ProjectPaths.normalize(path) ?: return@withContext false
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (content.length > 2 * 1024 * 1024 || bytes.any { it == 0.toByte() }) return@withContext false
        try {
            repository.saveFile(safePath, content)
            val stored = repository.getFile(safePath)
            stored != null && stored.content == content
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun getFile(path: String): ProjectFile? = withContext(Dispatchers.IO) {
        val safePath = ProjectPaths.normalize(path) ?: return@withContext null
        runCatching { repository.getFile(safePath) }.getOrNull()
    }

    suspend fun listFiles(): List<ProjectFile> = withContext(Dispatchers.IO) {
        runCatching { repository.listFiles() }.getOrDefault(emptyList())
    }

    suspend fun deleteFile(path: String): Boolean = withContext(Dispatchers.IO) {
        val safePath = ProjectPaths.normalize(path) ?: return@withContext false
        try {
            val existing = repository.getFile(safePath) ?: return@withContext false
            repository.deleteFile(existing.path)
            repository.getFile(safePath) == null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        runCatching { repository.count() }.getOrDefault(0)
    }

    /** SAF create intent for ZIP export. */
    fun createExportIntent(fileName: String): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/zip"
        putExtra(Intent.EXTRA_TITLE, fileName)
    }

    suspend fun exportToUri(uri: Uri, fileName: String = "mobiagent-project.zip"): Boolean = withContext(Dispatchers.IO) {
        try {
            val files = repository.listFiles()
            if (files.isEmpty()) return@withContext false
            val stream = context.contentResolver.openOutputStream(uri, "w") ?: return@withContext false
            stream.use { output ->
                val error = ProjectArchive.write(files, output)
                if (error != null) return@withContext false
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Import a ZIP from a SAF URI. Never silently overwrites: if any path already exists and
     * [overwriteExisting] is false, returns requiresOverwriteConfirmation with no writes.
     */
    suspend fun importFromUri(uri: Uri, overwriteExisting: Boolean = false): ProjectImportResult = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext ProjectImportResult(success = false, error = "Could not open the selected ZIP file.")
            val parsed = input.use { ProjectArchive.read(it) }
            if (parsed.error != null) {
                return@withContext ProjectImportResult(success = false, error = parsed.error)
            }
            val existingPaths = parsed.entries.map { it.first }.filter { repository.getFile(it) != null }
            if (existingPaths.isNotEmpty() && !overwriteExisting) {
                return@withContext ProjectImportResult(
                    success = false,
                    skippedExisting = existingPaths.size,
                    requiresOverwriteConfirmation = true,
                    error = "${existingPaths.size} file(s) already exist: ${existingPaths.take(5).joinToString()}. Confirm overwrite to continue."
                )
            }
            var imported = 0
            for ((path, content) in parsed.entries) {
                if (content.toByteArray(Charsets.UTF_8).any { it == 0.toByte() }) {
                    return@withContext ProjectImportResult(success = false, error = "Binary content rejected: $path")
                }
                repository.saveFile(path, content)
                val stored = repository.getFile(path)
                if (stored == null || stored.content != content) {
                    return@withContext ProjectImportResult(success = false, imported = imported, error = "Import verification failed for $path.")
                }
                imported++
            }
            val verifiedCount = parsed.entries.count { (path, content) -> repository.getFile(path)?.content == content }
            if (verifiedCount != parsed.entries.size) {
                return@withContext ProjectImportResult(success = false, imported = imported, error = "Not all imported files could be verified.")
            }
            ProjectImportResult(success = true, imported = imported)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProjectImportResult(success = false, error = "Project import failed (${e.javaClass.simpleName}).")
        }
    }

    suspend fun status(): ProjectBuildStatus = withContext(Dispatchers.IO) {
        val files = runCatching { repository.listFiles() }.getOrDefault(emptyList())
        ProjectBuildStatus(
            projectName = "MobiAgent Project",
            fileCount = files.size,
            lastBuild = null,
            lastTest = null,
            lastResult = "Heavy compilation offloaded to cloud/CI. ${files.size} file(s) in workspace."
        )
    }

    suspend fun clearAll(): Boolean = withContext(Dispatchers.IO) {
        try {
            repository.clearAll()
            repository.count() == 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        fun createImportIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
        }
    }
}
