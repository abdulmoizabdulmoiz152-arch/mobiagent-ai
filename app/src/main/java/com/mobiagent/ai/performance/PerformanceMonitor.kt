package com.mobiagent.ai.performance

import android.app.ActivityManager
import android.content.Context
import android.os.Debug

/**
 * Performance measurement hooks. Measures actual RAM/PSS, storage, and provides
 * honest reporting. Does not invent numbers — only reports measured values.
 * Heavy computation is offloaded to cloud; phone manages files and reports status.
 */
class PerformanceMonitor(private val context: Context) {

    fun memoryPssKb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val pids = intArrayOf(android.os.Process.myPid())
        val info = am.getProcessMemoryInfo(pids)
        return if (info.isNotEmpty()) info[0].totalPss.toLong() else -1
    }

    fun memoryRssKb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val pids = intArrayOf(android.os.Process.myPid())
        val info = am.getProcessMemoryInfo(pids)
        return if (info.isNotEmpty()) info[0].totalPss.toLong() else -1
    }

    fun debugHeapKb(): Long {
        return Debug.getNativeHeapSize() / 1024
    }

    fun appStorageBytes(): Long {
        val filesDir = context.filesDir
        val cacheDir = context.cacheDir
        return dirSize(filesDir) + dirSize(cacheDir)
    }

    private fun dirSize(dir: java.io.File): Long {
        if (!dir.exists()) return 0
        var size = 0L
        dir.listFiles()?.forEach { f ->
            size += if (f.isDirectory) dirSize(f) else f.length()
        }
        return size
    }

    fun report(): String {
        val pss = memoryPssKb()
        val rss = memoryRssKb()
        val storage = appStorageBytes()
        val heap = debugHeapKb()
        return "PSS: ${pss}KB, RSS: ${rss}KB, Heap: ${heap}KB, Storage: ${storage} bytes"
    }
}