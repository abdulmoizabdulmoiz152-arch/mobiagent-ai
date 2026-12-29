package com.mobiagent.ai.performance

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.util.Locale

/** Pure formatting helpers so reporting can be unit tested without Android. */
object PerformanceFormat {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "unavailable"
        val kb = 1024.0
        val mb = kb * 1024
        val gb = mb * 1024
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatDuration(millis: Long): String {
        val totalSec = (millis / 1000).coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "${h}h ${m}m ${s}s" else "${m}m ${s}s"
    }
}

data class StorageBreakdown(
    val filesBytes: Long,
    val cacheBytes: Long,
    val databaseBytes: Long,
    val totalAppBytes: Long,
    val freeInternalBytes: Long,
    val totalInternalBytes: Long
)

data class BatterySnapshot(
    val levelPercent: Int,
    val isCharging: Boolean,
    val temperatureC: Float,
    val voltageMv: Int,
    val health: String,
    val powerSaveMode: Boolean,
    val batteryPresent: Boolean
)

data class PerformanceSnapshot(
    val pssKb: Long,
    val rssKb: Long,
    val nativeHeapKb: Long,
    val javaHeapKb: Long,
    val cpuCores: Int,
    val lowRamDevice: Boolean,
    val maxMemoryClassMb: Int,
    val uptimeMs: Long,
    val storage: StorageBreakdown,
    val battery: BatterySnapshot
) {
    fun report(): String = buildString {
        appendLine("PSS: ${format(pssKb)} · RSS: ${format(rssKb)}")
        appendLine("Heap: native ${format(nativeHeapKb)} · managed ${format(javaHeapKb)}")
        appendLine("Device: $cpuCores CPU cores · low-RAM=${if (lowRamDevice) "yes" else "no"} · memory class=${maxMemoryClassMb} MB")
        appendLine("Uptime: ${PerformanceFormat.formatDuration(uptimeMs)}")
        appendLine(
            "Storage: app ${PerformanceFormat.formatBytes(storage.totalAppBytes)} " +
                "(files ${PerformanceFormat.formatBytes(storage.filesBytes)}, " +
                "cache ${PerformanceFormat.formatBytes(storage.cacheBytes)}, " +
                "DB ${PerformanceFormat.formatBytes(storage.databaseBytes)}) · " +
                "free ${PerformanceFormat.formatBytes(storage.freeInternalBytes)} " +
                "of ${PerformanceFormat.formatBytes(storage.totalInternalBytes)}"
        )
        appendLine(
            "Battery: ${battery.levelPercent}% · charging=${battery.isCharging} · " +
                "temp=${String.format(Locale.US, "%.1f", battery.temperatureC)}°C · " +
                "health=${battery.health} · power-save=${battery.powerSaveMode}"
        )
    }.trim()

    private fun format(kb: Long): String =
        if (kb < 0) "unavailable" else PerformanceFormat.formatBytes(kb * 1024)
}

/**
 * Real performance/storage/cache/battery instrumentation. Every number is measured from Android
 * APIs or /proc for the current process; unavailable values are reported honestly rather than
 * invented. Cache cleanup only touches the app's own cache directory and never user databases,
 * saved projects, memory, or the optional wake-word model.
 */
class PerformanceMonitor(private val context: Context) {

    fun memoryPssKb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return -1
        val info = am.getProcessMemoryInfo(intArrayOf(Process.myPid()))
        return if (info.isNotEmpty()) info[0].totalPss.toLong() else -1
    }

    /** Resident set size from /proc/self/statm (resident pages * page size). */
    fun memoryRssKb(): Long = try {
        val statm = File("/proc/self/statm").readText().trim().split(Regex("\\s+"))
        val residentPages = statm.getOrNull(1)?.toLongOrNull()
        if (residentPages == null) -1L else (residentPages * android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)) / 1024
    } catch (e: Exception) {
        -1L
    }

    fun debugHeapKb(): Long = runCatching { Debug.getNativeHeapAllocatedSize() / 1024 }.getOrDefault(-1L)

    fun javaHeapKb(): Long = runCatching {
        val runtime = Runtime.getRuntime()
        (runtime.totalMemory() - runtime.freeMemory()) / 1024
    }.getOrDefault(-1L)

    fun storage(): StorageBreakdown {
        val files = dirSize(context.filesDir)
        val cache = dirSize(context.cacheDir)
        val databases = dirSize(File(context.applicationInfo.dataDir, "databases"))
        val totalApp = files + cache + databases + dirSize(File(context.applicationInfo.dataDir, "shared_prefs"))
        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        return StorageBreakdown(
            filesBytes = files,
            cacheBytes = cache,
            databaseBytes = databases,
            totalAppBytes = totalApp,
            freeInternalBytes = stat?.availableBytes ?: -1L,
            totalInternalBytes = stat?.totalBytes ?: -1L
        )
    }

    fun battery(): BatterySnapshot {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val intent = runCatching {
            context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            (bm?.isCharging == true)
        // EXTRA_TEMPERATURE is tenths of a degree Celsius; voltage is millivolts.
        val tempRaw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val temperature = if (tempRaw == Int.MIN_VALUE) -1f else tempRaw / 10f
        val voltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        val healthCode = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
        val health = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over-voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            BatteryManager.BATTERY_HEALTH_UNKNOWN -> "unknown"
            else -> "unavailable"
        }
        return BatterySnapshot(
            levelPercent = if (level in 0..100) level else -1,
            isCharging = charging,
            temperatureC = temperature,
            voltageMv = voltage,
            health = health,
            powerSaveMode = pm?.isPowerSaveMode == true,
            batteryPresent = intent?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) ?: false
        )
    }

    fun snapshot(): PerformanceSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice == true
        val memClass = am?.memoryClass ?: -1
        return PerformanceSnapshot(
            pssKb = memoryPssKb(),
            rssKb = memoryRssKb(),
            nativeHeapKb = debugHeapKb(),
            javaHeapKb = javaHeapKb(),
            cpuCores = Runtime.getRuntime().availableProcessors(),
            lowRamDevice = lowRam,
            maxMemoryClassMb = memClass,
            uptimeMs = SystemClock.elapsedRealtime(),
            storage = storage(),
            battery = battery()
        )
    }

    fun appStorageBytes(): Long = storage().totalAppBytes

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0
        var size = 0L
        dir.listFiles()?.forEach { f ->
            size += if (f.isDirectory) dirSize(f) else f.length()
        }
        return size
    }

    /** Deletes only app cache contents and returns the measured bytes freed. */
    fun clearCache(): Long {
        val cacheDir = context.cacheDir
        val before = dirSize(cacheDir)
        cacheDir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
        val after = dirSize(cacheDir)
        return (before - after).coerceAtLeast(0L)
    }

    fun report(): String = snapshot().report()
}
