package com.mobiagent.ai.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.content.ContextCompat

data class LaunchableApp(val label: String, val packageName: String)

enum class AppFilterMode { ALL, SELECTED, UNSELECTED }

/** Pure discovery helpers so deduplication, sorting, and search filtering are unit-testable. */
object AppDiscoveryLogic {
    fun deduplicateAndSort(
        apps: List<LaunchableApp>,
        excludePackage: String? = null
    ): List<LaunchableApp> {
        val byPackage = LinkedHashMap<String, LaunchableApp>()
        for (app in apps) {
            val pkg = app.packageName.trim()
            if (pkg.isEmpty()) continue
            if (excludePackage != null && pkg == excludePackage) continue
            val label = app.label.trim().ifEmpty { pkg }
            val existing = byPackage[pkg]
            // Prefer a human-readable app label over a raw package name when duplicates exist.
            if (existing == null || (existing.label == pkg && label != pkg)) {
                byPackage[pkg] = LaunchableApp(label = label, packageName = pkg)
            }
        }
        return byPackage.values.sortedWith(
            compareBy<LaunchableApp> { it.label.lowercase() }.thenBy { it.packageName.lowercase() }
        )
    }

    fun filter(
        apps: List<LaunchableApp>,
        query: String,
        allowlist: Set<String>,
        mode: AppFilterMode = AppFilterMode.ALL
    ): List<LaunchableApp> {
        val q = query.trim().lowercase()
        return apps.filter { app ->
            val modeMatches = when (mode) {
                AppFilterMode.ALL -> true
                AppFilterMode.SELECTED -> app.packageName in allowlist
                AppFilterMode.UNSELECTED -> app.packageName !in allowlist
            }
            if (!modeMatches) return@filter false
            if (q.isEmpty()) return@filter true
            app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q)
        }
    }
}

class AppCatalog(private val context: Context) {
    fun listLaunchable(includeSelf: Boolean = false): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos: List<ResolveInfo> = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())
        val raw = infos.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName?.trim().orEmpty()
            if (pkg.isEmpty()) return@mapNotNull null
            val label = runCatching { ri.loadLabel(pm)?.toString()?.trim() }.getOrNull()
                ?.takeIf { it.isNotEmpty() } ?: pkg
            LaunchableApp(label = label, packageName = pkg)
        }
        return AppDiscoveryLogic.deduplicateAndSort(
            apps = raw,
            excludePackage = if (includeSelf) null else context.packageName
        )
    }

    fun loadIcon(packageName: String): Drawable? =
        runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()

    fun isInstalled(packageName: String): Boolean =
        runCatching { context.packageManager.getLaunchIntentForPackage(packageName) != null }.getOrDefault(false)

    fun launch(packageName: String): Boolean = runCatching {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        true
    }.getOrDefault(false)

    companion object {
        /** Registers a receiver for app install/remove/update broadcasts; returns an unregister callback. */
        fun registerPackageChangeListener(context: Context, onChanged: () -> Unit): () -> Unit {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_PACKAGE_ADDED,
                        Intent.ACTION_PACKAGE_REMOVED,
                        Intent.ACTION_PACKAGE_REPLACED -> onChanged()
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            runCatching {
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
            }
            return { runCatching { context.unregisterReceiver(receiver) } }
        }
    }
}
