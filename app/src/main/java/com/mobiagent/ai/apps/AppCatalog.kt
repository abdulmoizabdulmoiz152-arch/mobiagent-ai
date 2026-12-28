package com.mobiagent.ai.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo

data class LaunchableApp(val label: String, val packageName: String)

class AppCatalog(private val context: Context) {
    fun listLaunchable(): List<LaunchableApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos: List<ResolveInfo> = context.packageManager.queryIntentActivities(intent, 0)
        return infos.map { ri ->
            LaunchableApp(
                label = ri.loadLabel(context.packageManager).toString(),
                packageName = ri.activityInfo.packageName
            )
        }.sortedBy { it.label.lowercase() }
    }

    fun launch(packageName: String): Boolean {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }
}