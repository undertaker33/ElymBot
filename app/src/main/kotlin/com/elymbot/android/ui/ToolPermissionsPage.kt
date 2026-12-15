package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.data.AppToolPermissionMatrix as Matrix
import com.elymbot.android.data.ToolPermissionCatalogItem
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.PluginToolAvailability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private fun ToolPermissionCatalogItem.options(key: ToolPermissionKey) =
    if (Matrix.scope(key.source) in scopes) Matrix.levels(key) else emptyList()

private fun ToolPermissionCatalogItem.summary(settings: Map<ToolPermissionKey, ToolPermissionLevel>): Int {
    val keys = ToolPermissionSource.entries.map { ToolPermissionKey(toolId, it) }.filter { options(it).isNotEmpty() }
    return when {
        keys.isEmpty() -> R.string.tp_unsupported
        keys.all { Matrix.effective(it, settings) == ToolPermissionLevel.DENY } -> R.string.tp_blocked
        keys.any { Matrix.effective(it, settings) != options(it).first() } -> R.string.tp_limited
        keys.all { Matrix.effective(it, settings) == ToolPermissionLevel.SESSION_ONLY } -> R.string.tp_session
        keys.any { Matrix.effective(it, settings) == ToolPermissionLevel.SESSION_ONLY } -> R.string.tp_mixed
        else -> R.string.tp_default
    }
}

private val PluginToolAvailability.labelRes get() = when (this) {
    PluginToolAvailability.AVAILABLE -> R.string.tp_available
    PluginToolAvailability.DISABLED -> R.string.tp_disabled
    PluginToolAvailability.UNINSTALLED -> R.string.tp_uninstalled
    PluginToolAvailability.DENIED -> R.string.tp_denied
    PluginToolAvailability.INSTALLATION_UNAVAILABLE -> R.string.tp_unavailable
    PluginToolAvailability.PRECONDITION_MISSING -> R.string.tp_missing
}

private val ToolPermissionSource.labelRes get() = when (this) {
    ToolPermissionSource.APP_MAIN -> R.string.tp_main
    ToolPermissionSource.APP_PERSONA -> R.string.tp_persona
    ToolPermissionSource.QQ_OWNER -> R.string.tp_owner
    ToolPermissionSource.QQ_OTHER -> R.string.tp_other
    ToolPermissionSource.SCHEDULED -> R.string.tp_scheduled
}

private val ToolPermissionLevel.labelRes get() = when (this) {
    ToolPermissionLevel.ALLOW -> R.string.tp_allow
    ToolPermissionLevel.SESSION_ONLY -> R.string.tp_session
    ToolPermissionLevel.DENY -> R.string.tp_deny
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolPermissionsPage(
    catalogFlow: Flow<List<ToolPermissionCatalogItem>>,
    settingsFlow: Flow<Map<ToolPermissionKey, ToolPermissionLevel>>,
    save: suspend (ToolPermissionKey, ToolPermissionLevel) -> Unit,
    back: () -> Unit,
) {
    val items by catalogFlow.collectAsStateWithLifecycle(null)
    val catalog = items
    val settings by settingsFlow.collectAsStateWithLifecycle(null)
    val saved = settings
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember(selected) { mutableStateOf<ToolPermissionKey?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
            Text(stringResource(R.string.tp_title), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier.fillMaxWidth().then(LocalPageBodyMotion.current)
                .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
        ) body@{
            if (catalog.isNullOrEmpty() || saved == null) {
                EmptyMessage(
                    stringResource(if (catalog?.isEmpty() == true) R.string.tp_empty else R.string.tp_loading),
                    R.drawable.elym_lock,
                )
                return@body
            }
            val (builtIns, plugins) = catalog.partition { it.availability == null }
            for ((title, tools) in listOf(R.string.tp_builtin to builtIns, R.string.tp_plugins to plugins)) {
                if (tools.isEmpty()) continue
                Section(stringResource(title)) {
                    tools.forEach { tool ->
                        ListRow(
                            title = tool.name,
                            icon = if (tool.availability == null) R.drawable.elym_lock else R.drawable.elym_box,
                            subtitle = tool.availability?.let { stringResource(it.labelRes) },
                            badge = stringResource(tool.summary(saved)),
                            onClick = { selected = tool.toolId },
                        )
                    }
                }
            }
        }
    }
    val tool = catalog?.firstOrNull { it.toolId == selected } ?: return
    if (saved == null) return
    Sheet(tool.name, { selected = null }, maxContentHeightFraction = 0.85f, canDismiss = !saving) {
        tool.availability?.let { Text(stringResource(it.labelRes), color = Muted) }
        ToolPermissionSource.entries.forEach { source ->
            val key = ToolPermissionKey(tool.toolId, source)
            val options = tool.options(key)
            val current = Matrix.effective(key, saved)
            Text(stringResource(source.labelRes), color = Ink, fontWeight = FontWeight.SemiBold)
            if (options.isEmpty()) {
                Text(stringResource(R.string.tp_unsupported), color = Muted)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { level ->
                        FilterChip(
                            selected = level == current,
                            enabled = !saving && (tool.availability == null ||
                                tool.availability == PluginToolAvailability.AVAILABLE),
                            label = { Text(stringResource(level.labelRes)) },
                            onClick = {
                                if (!saving && current != level) {
                                    saving = true
                                    failed = null
                                    scope.launch {
                                        try {
                                            save(key, level)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            failed = key
                                        } finally {
                                            saving = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
                if (failed == key) Text(stringResource(R.string.tp_error), color = Danger)
            }
        }
    }
}
