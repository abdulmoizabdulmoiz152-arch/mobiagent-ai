package com.mobiagent.ai.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.apps.AppCatalog
import com.mobiagent.ai.apps.AppDiscoveryLogic
import com.mobiagent.ai.apps.AppFilterMode
import com.mobiagent.ai.apps.LaunchableApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared dynamic installed-app selector used by AppsTab, SettingsScreen, and OnboardingScreen.
 *
 * Discovers all user-launchable apps dynamically via PackageManager ACTION_MAIN + CATEGORY_LAUNCHER
 * (no hardcoded subset, no arbitrary count cap), deduplicates by package name, loads real app
 * icons lazily with a bounded cache, supports search/filtering, and refreshes automatically when
 * apps are installed, updated, or removed.
 */
@Composable
fun AppSelector(
    appCatalog: AppCatalog,
    selectedPackages: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier,
    showLaunchButton: Boolean = false,
    onLaunchError: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<LaunchableApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(AppFilterMode.ALL) }
    val iconCache = remember { LruCache<String, ImageBitmap>(64) }

    // Automatically refresh when apps are installed, updated, or uninstalled.
    DisposableEffect(context) {
        val unregister = AppCatalog.registerPackageChangeListener(context) {
            iconCache.evictAll()
            refreshTrigger++
        }
        onDispose { unregister() }
    }

    LaunchedEffect(refreshTrigger) {
        loading = true
        loadError = null
        val result = runCatching {
            withContext(Dispatchers.IO) { appCatalog.listLaunchable() }
        }
        result.onSuccess {
            apps = it
        }.onFailure { err ->
            loadError = "Could not load installed apps (${err.javaClass.simpleName})."
        }
        loading = false
    }

    val filtered = remember(apps, searchQuery, selectedPackages, filterMode) {
        AppDiscoveryLogic.filter(apps, searchQuery, selectedPackages, filterMode)
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "${selectedPackages.intersect(apps.map { it.packageName }.toSet()).size} selected · ${apps.size} launchable app(s) found",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Search apps (name or package)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    TextButton(onClick = { searchQuery = "" }) { Text("Clear") }
                }
            }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = filterMode == AppFilterMode.ALL,
                onClick = { filterMode = AppFilterMode.ALL },
                label = { Text("All") }
            )
            FilterChip(
                selected = filterMode == AppFilterMode.SELECTED,
                onClick = { filterMode = AppFilterMode.SELECTED },
                label = { Text("Allowed") }
            )
            FilterChip(
                selected = filterMode == AppFilterMode.UNSELECTED,
                onClick = { filterMode = AppFilterMode.UNSELECTED },
                label = { Text("Blocked") }
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = { refreshTrigger++ }) { Text("Refresh") }
            OutlinedButton(
                enabled = filtered.isNotEmpty(),
                onClick = { onSelectionChange(selectedPackages + filtered.map { it.packageName }.toSet()) }
            ) { Text("Allow shown") }
            if (selectedPackages.isNotEmpty()) {
                TextButton(onClick = { onSelectionChange(emptySet()) }) { Text("Clear all") }
            }
        }
        when {
            loading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Discovering installed apps…", style = MaterialTheme.typography.bodySmall)
                }
            }
            loadError != null -> {
                Text(loadError.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            filtered.isEmpty() -> {
                Text(
                    if (apps.isEmpty()) "No launchable apps detected on this device."
                    else "No apps match \"$searchQuery\" in the selected filter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
            else -> {
                LazyColumn(
                    modifier = listModifier,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        val allowed = app.packageName in selectedPackages
                        AppSelectorRow(
                            app = app,
                            allowed = allowed,
                            appCatalog = appCatalog,
                            iconCache = iconCache,
                            showLaunchButton = showLaunchButton,
                            onToggle = { checked ->
                                val next = if (checked) selectedPackages + app.packageName else selectedPackages - app.packageName
                                onSelectionChange(next)
                            },
                            onLaunch = {
                                val launched = appCatalog.launch(app.packageName)
                                if (!launched) {
                                    onLaunchError?.invoke("Could not open ${app.label} (${app.packageName}).")
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppSelectorRow(
    app: LaunchableApp,
    allowed: Boolean,
    appCatalog: AppCatalog,
    iconCache: LruCache<String, ImageBitmap>,
    showLaunchButton: Boolean,
    onToggle: (Boolean) -> Unit,
    onLaunch: () -> Unit
) {
    val iconBitmap by produceState<ImageBitmap?>(initialValue = iconCache.get(app.packageName), key1 = app.packageName) {
        if (value == null) {
            val loaded = withContext(Dispatchers.IO) {
                appCatalog.loadIcon(app.packageName)?.toBoundedBitmap(96)?.asImageBitmap()
            }
            if (loaded != null) {
                iconCache.put(app.packageName, loaded)
                value = loaded
            }
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = allowed, onCheckedChange = onToggle)
            val bmp = iconBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = app.label,
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp))
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            app.label.take(1).uppercase(),
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (allowed) "Allowlisted" else "Not allowlisted",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (allowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (showLaunchButton) {
                Spacer(Modifier.width(6.dp))
                Button(
                    onClick = onLaunch,
                    enabled = allowed
                ) { Text("Open") }
            }
        }
    }
}

private fun Drawable.toBoundedBitmap(sizePx: Int): Bitmap {
    if (this is BitmapDrawable && bitmap != null && !bitmap.isRecycled) {
        return if (bitmap.width <= sizePx && bitmap.height <= sizePx) bitmap
        else Bitmap.createScaledBitmap(bitmap, sizePx, sizePx, true)
    }
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    setBounds(0, 0, canvas.width, canvas.height)
    draw(canvas)
    return bmp
}
