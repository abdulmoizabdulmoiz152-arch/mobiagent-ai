package com.mobiagent.ai.wake

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Metadata for the openly licensed Vosk small English wake-word model.
 * Source: https://alphacephei.com/vosk/models (vosk-model-small-en-us-0.15, Apache 2.0).
 * Integrity values are checked after download; no model is loaded until verification passes.
 */
data class WakeWordModelSpec(
    val name: String,
    val url: String,
    val expectedMd5: String,
    val expectedSha256: String,
    val sizeBytes: Long,
    val licenseName: String,
    val licenseUrl: String,
    val maxUncompressedBytes: Long = 250L * 1024 * 1024,
    val maxEntries: Int = 500,
    val markerRelativePath: String = "conf/model.conf",
    val requiredPaths: List<String> = listOf(markerRelativePath)
)

object WakeWordModelProvisioner {
    val SPEC = WakeWordModelSpec(
        name = "vosk-model-small-en-us-0.15",
        url = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
        expectedMd5 = "09ab50ccd62b674cbaa231b825f9c1cb",
        expectedSha256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498",
        sizeBytes = 41_205_931L,
        licenseName = "Apache License 2.0",
        licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0",
        requiredPaths = listOf(
            "conf/model.conf",
            "am/final.mdl",
            "graph/HCLr.fst",
            "graph/Gr.fst",
            "ivector/final.ie"
        )
    )

    fun modelRoot(context: Context): File = File(context.filesDir, "vosk-models")
    fun modelDir(context: Context): File = File(modelRoot(context), SPEC.name)
    fun modelDir(context: Context, spec: WakeWordModelSpec): File = File(modelRoot(context), spec.name)

    fun isModelDirectoryValid(dir: File, spec: WakeWordModelSpec = SPEC): Boolean {
        if (!dir.isDirectory) return false
        val paths = spec.requiredPaths.ifEmpty { listOf(spec.markerRelativePath) }
        return paths.all { rel ->
            val file = File(dir, rel)
            file.isFile && file.length() > 0L
        }
    }

    fun isInstalled(context: Context, spec: WakeWordModelSpec = SPEC): Boolean =
        isModelDirectoryValid(modelDir(context, spec), spec)

    sealed class ProvisionResult {
        data class Success(val modelDir: File) : ProvisionResult()
        data class Failure(val message: String) : ProvisionResult()
    }
}

/** Pure file-integrity and archive-safety helpers shared by provisioning and unit tests. */
object WakeWordArchive {
    fun checksum(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verifyZipSafe(zipFile: File, spec: WakeWordModelSpec, onProgress: (Long) -> Unit = {}): String? {
        if (!zipFile.isFile) return "Downloaded model archive is missing."
        if (spec.sizeBytes > 0 && zipFile.length() != spec.sizeBytes) {
            return "Model archive size mismatch (expected ${spec.sizeBytes} bytes, got ${zipFile.length()})."
        }
        if (spec.expectedMd5.isNotBlank() || spec.expectedSha256.isNotBlank()) {
            val md5Digest = if (spec.expectedMd5.isNotBlank()) MessageDigest.getInstance("MD5") else null
            val shaDigest = if (spec.expectedSha256.isNotBlank()) MessageDigest.getInstance("SHA-256") else null
            FileInputStream(zipFile).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md5Digest?.update(buf, 0, read)
                    shaDigest?.update(buf, 0, read)
                }
            }
            if (md5Digest != null) {
                val md5 = md5Digest.digest().joinToString("") { "%02x".format(it) }
                if (!md5.equals(spec.expectedMd5, ignoreCase = true)) {
                    return "Model archive MD5 verification failed."
                }
            }
            if (shaDigest != null) {
                val sha = shaDigest.digest().joinToString("") { "%02x".format(it) }
                if (!sha.equals(spec.expectedSha256, ignoreCase = true)) {
                    return "Model archive SHA-256 verification failed."
                }
            }
        }
        var entries = 0
        var totalBytes = 0L
        val prefix = spec.name + "/"
        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entries++
                    if (entries > spec.maxEntries) return "Model archive has too many entries."
                    val name = entry.name
                    if (name.startsWith("/") || name.contains("..") || name.contains("\\")) {
                        return "Model archive contains an unsafe path."
                    }
                    if (!name.startsWith(prefix)) {
                        return "Model archive has an unexpected top-level entry."
                    }
                    if (!entry.isDirectory) {
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val read = zis.read(buf)
                            if (read <= 0) break
                            totalBytes += read
                            if (totalBytes > spec.maxUncompressedBytes) {
                                return "Model archive expands beyond the allowed size."
                            }
                            onProgress(totalBytes)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return "Model archive is corrupted or unreadable (${e.javaClass.simpleName})."
        }
        return null
    }

    fun extractSafe(zipFile: File, destinationRoot: File, spec: WakeWordModelSpec): String? {
        if (!destinationRoot.exists() && !destinationRoot.mkdirs()) return "Could not create model folder."
        val canonicalRoot = destinationRoot.canonicalFile
        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val target = File(destinationRoot, entry.name).canonicalFile
                    if (!target.path.startsWith(canonicalRoot.path + File.separator)) {
                        return "Model archive contains an unsafe path."
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            while (true) {
                                val read = zis.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
            val marker = File(File(destinationRoot, spec.name), spec.markerRelativePath)
            if (!marker.isFile || marker.length() <= 0) return "Downloaded model is incomplete (missing model files)."
            return null
        } catch (e: Exception) {
            return "Could not extract model archive (${e.javaClass.simpleName})."
        }
    }
}

/**
 * Explicit, user-initiated wake-word model provisioning:
 * storage check -> download with progress -> checksum/integrity check -> safe atomic extract.
 * Cancellation and failures clean up partial files.
 */
class WakeWordModelDownloader(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build(),
    private val spec: WakeWordModelSpec = WakeWordModelProvisioner.SPEC,
    private val freeBytesProvider: (Context) -> Long = { ctx ->
        runCatching { StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L)
    }
) {
    fun isInstalled(): Boolean = WakeWordModelProvisioner.isInstalled(context, spec)

    /** True when the verified offline archive is packaged inside this APK. */
    fun bundledAssetAvailable(): Boolean = runCatching {
        context.assets.open(BUNDLED_ASSET_NAME).use { it.read() >= 0 }
    }.getOrDefault(false)

    suspend fun provision(
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): WakeWordModelProvisioner.ProvisionResult {
        if (isInstalled()) {
            return WakeWordModelProvisioner.ProvisionResult.Success(WakeWordModelProvisioner.modelDir(context, spec))
        }
        val requiredFree = spec.sizeBytes * 2 + 24L * 1024 * 1024
        val free = freeBytesProvider(context)
        if (free in 1 until requiredFree) {
            return WakeWordModelProvisioner.ProvisionResult.Failure(
                "Not enough free storage. About ${(requiredFree / (1024 * 1024))} MB is required; " +
                    "${(free / (1024 * 1024))} MB available."
            )
        }
        val cacheDir = context.cacheDir
        val zipFile = File(cacheDir, "wake_model_download.zip")
        val staging = File(WakeWordModelProvisioner.modelRoot(context), ".staging_${System.currentTimeMillis()}")
        try {
            if (zipFile.exists()) zipFile.delete()
            val downloadResult = downloadToFile(zipFile, onProgress)
            if (downloadResult != null) return WakeWordModelProvisioner.ProvisionResult.Failure(downloadResult)

            val integrityError = WakeWordArchive.verifyZipSafe(zipFile, spec)
            if (integrityError != null) return WakeWordModelProvisioner.ProvisionResult.Failure(integrityError)

            val extractError = withContext(Dispatchers.IO) { WakeWordArchive.extractSafe(zipFile, staging, spec) }
            if (extractError != null) return WakeWordModelProvisioner.ProvisionResult.Failure(extractError)

            val extracted = File(staging, spec.name)
            if (!WakeWordModelProvisioner.isModelDirectoryValid(extracted, spec)) {
                return WakeWordModelProvisioner.ProvisionResult.Failure("Model files were not found after extraction.")
            }
            val finalDir = WakeWordModelProvisioner.modelDir(context, spec)
            val parent = finalDir.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!extracted.renameTo(finalDir)) {
                return WakeWordModelProvisioner.ProvisionResult.Failure("Could not move model into its final location.")
            }
            return WakeWordModelProvisioner.ProvisionResult.Success(finalDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return WakeWordModelProvisioner.ProvisionResult.Failure("Model provisioning failed (${e.javaClass.simpleName}).")
        } finally {
            runCatching { zipFile.delete() }
            runCatching { if (staging.exists()) staging.deleteRecursively() }
        }
    }

    /**
     * Installs the verified wake-word model bundled in the APK assets (offline, no network).
     * Used automatically when the assistant starts so hands-free wake detection is reliable
     * without requiring a manual download.
     */
    suspend fun installBundledFromAssets(): WakeWordModelProvisioner.ProvisionResult {
        if (isInstalled()) {
            return WakeWordModelProvisioner.ProvisionResult.Success(WakeWordModelProvisioner.modelDir(context, spec))
        }
        val requiredFree = spec.sizeBytes * 2 + 24L * 1024 * 1024
        val free = freeBytesProvider(context)
        if (free in 1 until requiredFree) {
            return WakeWordModelProvisioner.ProvisionResult.Failure(
                "Not enough free storage. About ${(requiredFree / (1024 * 1024))} MB is required; " +
                    "${(free / (1024 * 1024))} MB available."
            )
        }
        val zipFile = File(context.cacheDir, "wake_model_bundled.zip")
        val staging = File(WakeWordModelProvisioner.modelRoot(context), ".staging_bundled_${System.currentTimeMillis()}")
        try {
            withContext(Dispatchers.IO) {
                context.assets.open(BUNDLED_ASSET_NAME).use { input ->
                    FileOutputStream(zipFile).use { out ->
                        input.copyTo(out, 64 * 1024)
                    }
                }
            }
            val integrityError = withContext(Dispatchers.IO) { WakeWordArchive.verifyZipSafe(zipFile, spec) }
            if (integrityError != null) return WakeWordModelProvisioner.ProvisionResult.Failure(integrityError)
            val extractError = withContext(Dispatchers.IO) { WakeWordArchive.extractSafe(zipFile, staging, spec) }
            if (extractError != null) return WakeWordModelProvisioner.ProvisionResult.Failure(extractError)
            val extracted = File(staging, spec.name)
            if (!WakeWordModelProvisioner.isModelDirectoryValid(extracted, spec)) {
                return WakeWordModelProvisioner.ProvisionResult.Failure("Bundled model files were not found after extraction.")
            }
            val finalDir = WakeWordModelProvisioner.modelDir(context, spec)
            finalDir.parentFile?.mkdirs()
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!extracted.renameTo(finalDir)) {
                return WakeWordModelProvisioner.ProvisionResult.Failure("Could not move bundled model into its final location.")
            }
            return WakeWordModelProvisioner.ProvisionResult.Success(finalDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return WakeWordModelProvisioner.ProvisionResult.Failure("Bundled model install failed (${e.javaClass.simpleName}).")
        } finally {
            runCatching { zipFile.delete() }
            runCatching { if (staging.exists()) staging.deleteRecursively() }
        }
    }

    private suspend fun downloadToFile(dest: File, onProgress: (Long, Long) -> Unit): String? {
        val request = Request.Builder().url(spec.url).header("User-Agent", "MobiAgent/2.0").build()
        val call = client.newCall(request)
        val job = coroutineContext[kotlinx.coroutines.Job]
        job?.invokeOnCompletion { if (job.isCancelled) runCatching { call.cancel() } }
        return try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) return@withContext "Model download failed (HTTP ${response.code})."
                    val body = response.body ?: return@withContext "Model download returned an empty response."
                    val total = body.contentLength().takeIf { it > 0 } ?: spec.sizeBytes
                    var downloaded = 0L
                    var lastReport = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(dest).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                downloaded += read
                                if (downloaded - lastReport >= 256 * 1024) {
                                    lastReport = downloaded
                                    onProgress(downloaded, total)
                                }
                            }
                        }
                    }
                    onProgress(downloaded, total)
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Model download failed: ${e.javaClass.simpleName}"
        }
    }

    companion object {
        const val BUNDLED_ASSET_NAME = "vosk-model-small-en-us-0.15.zip"
    }
}
