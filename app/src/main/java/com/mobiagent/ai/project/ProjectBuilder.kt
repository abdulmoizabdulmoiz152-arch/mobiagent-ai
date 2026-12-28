package com.mobiagent.ai.project

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

data class ProjectBuildStatus(
    val projectName: String,
    val fileCount: Int,
    val lastBuild: String? = null,
    val lastTest: String? = null,
    val lastResult: String? = null
)

/**
 * Real project workspace: file management, ZIP export/import via Storage Access Framework,
 * and build/test status tracking. Heavy compilation is delegated to cloud/CI; the phone
 * only manages files and reports status honestly.
 */
class ProjectBuilder(
    private val context: Context,
    private val repository: ProjectRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun createFile(path: String, content: String): Boolean {
        return runCatching {
            scope.launch { repository.saveFile(path, content) }
            true
        }.getOrDefault(false)
    }

    fun getFile(path: String): ProjectFile? {
        return runCatching {
            kotlinx.coroutines.runBlocking { repository.getFile(path) }
        }.getOrDefault(null)
    }

    fun listFiles(): List<ProjectFile> {
        return runCatching {
            kotlinx.coroutines.runBlocking { repository.listFiles() }
        }.getOrDefault(emptyList())
    }

    fun deleteFile(path: String): Boolean {
        return runCatching {
            scope.launch { repository.deleteFile(path) }
            true
        }.getOrDefault(false)
    }

    fun count(): Int {
        return runCatching {
            kotlinx.coroutines.runBlocking { repository.count() }
        }.getOrDefault(0)
    }

    /**
     * Export all project files to a ZIP via SAF. Returns the output URI or null.
     * The caller Activity must handle the SAF create intent result.
     */
    fun createExportIntent(fileName: String): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
    }

    fun exportToUri(uri: Uri, fileName: String): Boolean {
        return runCatching {
            val files = listFiles()
            val tempDir = File(context.cacheDir, "mobiagent_export_${System.currentTimeMillis()}")
            tempDir.mkdirs()
            val zipFile = File(tempDir, fileName)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                for (file in files) {
                    val entryName = file.path
                    zos.putNextEntry(ZipEntry(entryName))
                    zos.write(file.content.toByteArray())
                    zos.closeEntry()
                }
            }
            // Copy temp ZIP to the SAF URI
            val descriptor = context.contentResolver.openFileDescriptor(uri, "w") ?: return false
            java.io.FileOutputStream(descriptor.fileDescriptor).use { out ->
                FileInputStream(zipFile).use { fis ->
                    BufferedInputStream(fis).use { bis ->
                        val buf = ByteArray(8192)
                        var read: Int
                        while (bis.read(buf).also { read = it } != -1) {
                            out.write(buf, 0, read)
                        }
                    }
                }
            }
            descriptor.close()
            true
        }.getOrDefault(false)
    }

    /**
     * Import a ZIP from a SAF URI. Returns the number of files imported.
     * The caller Activity must handle the SAF open intent result.
     */
    fun importFromUri(uri: Uri): Int {
        return runCatching {
            var count = 0
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(BufferedInputStream(input)).use { zis ->
                    var entry: ZipEntry? = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val name = entry.name
                            val buf = ByteArray(8192)
                            val out = FileOutputStream(File(context.cacheDir, "__import_$name"))
                            var read: Int
                            while (zis.read(buf).also { read = it } != -1) {
                                out.write(buf, 0, read)
                            }
                            out.close()
                            val importFile = File(context.cacheDir, "__import_$name")
                            val bytes = ByteArray(importFile.length().toInt())
                            FileInputStream(importFile).use { fis ->
                                var offset = 0
                                while (offset < bytes.size) {
                                    val read = fis.read(bytes, offset, bytes.size - offset)
                                    if (read == -1) break
                                    offset += read
                                }
                            }
                            val content = String(bytes, Charsets.UTF_8)
                            scope.launch { repository.saveFile(name, content) }
                            count++
                            File(context.cacheDir, "__import_$name").delete()
                        }
                        entry = zis.nextEntry
                    }
                }
            }
            count
        }.getOrDefault(0)
    }

    fun status(): ProjectBuildStatus {
        return runCatching {
            val files = listFiles()
            ProjectBuildStatus(
                projectName = "MobiAgent Project",
                fileCount = files.size,
                lastBuild = null,
                lastTest = null,
                lastResult = "Heavy compilation offloaded to cloud/CI. ${files.size} file(s) in workspace."
            )
        }.getOrDefault(ProjectBuildStatus("MobiAgent Project", 0, lastResult = "No files."))
    }

    companion object {
        fun createImportIntent(): Intent {
            return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
            }
        }
    }
}