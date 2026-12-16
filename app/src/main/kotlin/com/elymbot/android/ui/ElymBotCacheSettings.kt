package com.elymbot.android.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.R
import com.elymbot.android.diagnostics.AndroidCacheSettingsHost
import com.elymbot.android.diagnostics.CacheOwnerInspectionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
private fun cacheHost(): AndroidCacheSettingsHost =
    (LocalContext.current.applicationContext as ElymBotApplication).cacheSettingsHost

private suspend fun AndroidCacheSettingsHost.measureCache() = try {
    inspect()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    emptyList<CacheOwnerInspectionResult>()
}

@Composable
internal fun cacheSummaryLabel(current: Boolean): String? {
    val host = cacheHost()
    var summary by remember(host) { mutableStateOf<Long?>(null) }
    LaunchedEffect(host, current) {
        if (current) {
            summary = host.measureCache().takeIf { rows ->
                rows.isNotEmpty() && rows.all { !it.failed && it.usage != null }
            }?.sumOf { it.usage?.reclaimableBytes ?: 0L }
        }
    }
    return summary?.let { Formatter.formatFileSize(LocalContext.current, it) }
}

@Composable
internal fun CacheSettingsPage(back: () -> Unit, host: AndroidCacheSettingsHost = cacheHost()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember(host) { mutableStateOf<List<CacheOwnerInspectionResult>>(emptyList()) }
    var busy by remember(host) { mutableStateOf(true) }
    var feedback by remember(host) { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        rows = host.measureCache()
        busy = false
    }
    LaunchedEffect(host) { refresh() }
    val known = rows.filter { !it.failed && it.usage != null }
    val incomplete = rows.isEmpty() || known.size != rows.size
    val usage = known.mapNotNull { it.usage }
    // PRoot checks active directory locks only at cleanup time.
    val canClean = usage.any { it.reclaimableItems > 0 || it.reclaimableBytes > 0 } ||
        rows.any { !it.failed && it.ownerId == "proot_temp" && it.usage == null }
    fun size(bytes: Long) = Formatter.formatFileSize(context, bytes)

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
            Text(
                stringResource(R.string.cache_title), color = Ink, fontSize = 20.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() },
            )
        }
        Column(
            Modifier.fillMaxWidth().then(LocalPageBodyMotion.current)
                .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Section(stringResource(R.string.cache_total)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        when {
                            busy -> stringResource(R.string.cache_busy)
                            usage.isEmpty() -> stringResource(R.string.cache_unavailable)
                            incomplete -> stringResource(R.string.cache_partial, size(usage.sumOf { it.reclaimableBytes }))
                            else -> size(usage.sumOf { it.reclaimableBytes })
                        },
                        color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    )
                    feedback?.let { Text(it, color = Ink) }
                    Action(
                        stringResource(R.string.cache_clean),
                        onClick = {
                            if (!busy) {
                                busy = true
                                feedback = null
                                scope.launch {
                                    feedback = try {
                                        val results = host.clean()
                                        val successes = results.filterNot { it.failed }.mapNotNull { it.result }
                                        when {
                                            successes.isEmpty() -> context.getString(R.string.cache_clean_failed)
                                            else -> context.getString(
                                                if (successes.size == results.size) R.string.cache_done
                                                else R.string.cache_some_failed,
                                                size(successes.sumOf { it.reclaimedBytes }),
                                            )
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        context.getString(R.string.cache_clean_failed)
                                    }
                                    refresh()
                                }
                            }
                        },
                        primary = true,
                        enabled = !busy && canClean,
                    )
                    if (incomplete && !busy) {
                        Action(stringResource(R.string.cache_retry), {
                            busy = true
                            feedback = null
                            scope.launch { refresh() }
                        })
                    }
                }
            }
            if (rows.isNotEmpty()) {
                Section(stringResource(R.string.cache_details)) {
                    rows.forEach { row ->
                        val data = row.usage
                        CacheRow(
                            row.ownerId,
                            when {
                                row.failed -> stringResource(R.string.cache_measure_failed)
                                data == null -> stringResource(R.string.cache_unavailable)
                                else -> size(data.reclaimableBytes)
                            },
                        )
                    }
                }
                val protected = known.filter { (it.usage?.protectedItems ?: 0) > 0 || (it.usage?.protectedBytes ?: 0) > 0 }
                if (protected.isNotEmpty()) {
                    Section(stringResource(R.string.cache_protected)) {
                        protected.forEach { row ->
                            row.usage?.let {
                                CacheRow(row.ownerId, stringResource(R.string.cache_count, it.protectedItems, size(it.protectedBytes)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheRow(id: String, value: String) {
    val label = when (id) {
        "container_logs" -> R.string.cache_container
        "plugin-directory-index" -> R.string.cache_directory
        "proot_temp" -> R.string.cache_temp
        "resumable-artifacts" -> R.string.cache_downloads
        "tool-results" -> R.string.cache_tools
        "runtime_events" -> R.string.cache_events
        "media-assets" -> R.string.cache_media
        "diagnostic_exports" -> R.string.cache_exports
        else -> R.string.cache_other
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(label), Modifier.weight(1f), color = Ink)
        Text(value, color = Muted)
    }
}
