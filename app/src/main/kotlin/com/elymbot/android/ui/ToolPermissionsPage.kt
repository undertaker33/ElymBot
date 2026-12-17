package com.elymbot.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.foundation.Canvas
import androidx.compose.material3.IconButton
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.*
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
    if (Matrix.scope(key.source) in scopes) Matrix.levels(key, access) else emptyList()

private fun ToolPermissionCatalogItem.summary(settings: Map<ToolPermissionKey, ToolPermissionLevel>): Int {
    val keys = ToolPermissionSource.entries.map { ToolPermissionKey(toolId, it, accountScope) }.filter { options(it).isNotEmpty() }
    return when {
        keys.isEmpty() -> R.string.tp_unsupported
        keys.all { Matrix.effective(it, settings, access) == ToolPermissionLevel.DENY } -> R.string.tp_blocked
        keys.all { options(it).first() == ToolPermissionLevel.DENY } ->
            if (keys.all { Matrix.effective(it, settings, access) == ToolPermissionLevel.ALLOW }) {
                R.string.tp_allowed
            } else R.string.tp_mixed
        keys.any { Matrix.effective(it, settings, access) != options(it).first() } -> R.string.tp_limited
        keys.all { Matrix.effective(it, settings, access) == ToolPermissionLevel.SESSION_ONLY } -> R.string.tp_results
        keys.any { Matrix.effective(it, settings, access) == ToolPermissionLevel.SESSION_ONLY } -> R.string.tp_mixed
        else -> R.string.tp_default
    }
}

private val ToolPermissionCatalogItem.selectionId
    get() = arrayListOf(toolId, accountScope?.pluginId, accountScope?.installationId, accountScope?.accountId, access?.name)

@Composable
private fun ToolPermissionCatalogItem.displayName(): String =
    accountScope?.let { stringResource(R.string.tp_account_tool, name, it.accountId) } ?: name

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
    ToolPermissionSource.PLATFORM_OWNER -> R.string.tp_owner
    ToolPermissionSource.PLATFORM_OTHER -> R.string.tp_other
    ToolPermissionSource.SCHEDULED -> R.string.tp_scheduled
}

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
    var selected by rememberSaveable { mutableStateOf<ArrayList<String?>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember(selected) { mutableStateOf<ToolPermissionKey?>(null) }
    val scope = rememberCoroutineScope()
    val listScroll = rememberScrollState()
    val tool = catalog?.firstOrNull { it.selectionId == selected }
    LaunchedEffect(selected, catalog) {
        if (catalog != null && tool == null) selected = null
    }
    val goBack: () -> Unit = {
        if (!saving) {
            if (selected != null) selected = null else back()
        }
    }
    BackHandler(enabled = selected != null || saving, onBack = goBack)
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PermissionBackButton(enabled = !saving, onClick = goBack)
            Text(tool?.displayName() ?: stringResource(R.string.tp_title), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        if (tool != null && saved != null) {
            PermissionEditor(tool, saved, saving, failed) { key, level ->
                if (!saving) {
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
            }
            return@Column
        }
        Column(
            Modifier.fillMaxWidth().then(LocalPageBodyMotion.current)
                .verticalScroll(listScroll).padding(horizontal = 18.dp, vertical = 12.dp),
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
                            title = tool.displayName(),
                            icon = if (tool.availability == null) R.drawable.elym_lock else R.drawable.elym_box,
                            subtitle = tool.availability?.let { stringResource(it.labelRes) },
                            badge = if (tool.available) stringResource(tool.summary(saved)) else null,
                            onClick = { selected = tool.selectionId },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionBackButton(enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.elym_back)
    val tint = if (enabled) Accent else Accent.copy(alpha = 0.45f)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        // Match elym_back's 24-unit viewport without relying on vector tint.
        Canvas(Modifier.size(22.dp)) {
            val unit = size.minDimension / 24f
            val tip = Offset(8 * unit, 12 * unit)
            drawLine(tint, Offset(14 * unit, 6 * unit), tip, 1.75f * unit, StrokeCap.Round)
            drawLine(tint, tip, Offset(14 * unit, 18 * unit), 1.75f * unit, StrokeCap.Round)
        }
    }
}

private val ToolPermissionCatalogItem.available: Boolean
    get() = availability == null || availability == PluginToolAvailability.AVAILABLE

@Composable
private fun PermissionEditor(
    tool: ToolPermissionCatalogItem,
    saved: Map<ToolPermissionKey, ToolPermissionLevel>,
    saving: Boolean,
    failed: ToolPermissionKey?,
    change: (ToolPermissionKey, ToolPermissionLevel) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().then(LocalPageBodyMotion.current)
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        tool.availability?.let { Text(stringResource(it.labelRes), color = Muted) }
        Group {
            ToolPermissionSource.entries.forEachIndexed { index, source ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Line)
                val key = ToolPermissionKey(tool.toolId, source, tool.accountScope)
                val options = tool.options(key)
                val current = Matrix.effective(key, saved, tool.access)
                val enabled = !saving && tool.available
                val title = stringResource(source.labelRes)
                when {
                    options.isEmpty() -> {
                        Column(Modifier.fillMaxWidth().padding(16.dp).semantics(mergeDescendants = true) {}) {
                            Text(title, color = Ink)
                            Text(stringResource(R.string.tp_unsupported), color = Muted)
                        }
                    }
                    options.size == 2 -> {
                        val grant = options.single { it != ToolPermissionLevel.DENY }
                        val checked = tool.available && current == grant
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 60.dp)
                                .toggleable(checked, enabled, Role.Switch) { on ->
                                    change(key, if (on) grant else ToolPermissionLevel.DENY)
                                }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(title, color = Ink)
                                if (grant == ToolPermissionLevel.SESSION_ONLY) {
                                    val range = if (source == ToolPermissionSource.SCHEDULED) {
                                        R.string.tp_main_results
                                    } else R.string.tp_results
                                    Text(stringResource(range), color = Muted)
                                }
                            }
                            RightAlignedSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
                        }
                    }
                    else -> {
                        Column(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 8.dp)) {
                            Text(
                                title, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).semantics { heading() },
                                color = Ink, fontWeight = FontWeight.Bold,
                            )
                            options.forEach { level ->
                                val label = stringResource(when (level) {
                                    ToolPermissionLevel.ALLOW -> R.string.tp_allow
                                    ToolPermissionLevel.SESSION_ONLY -> R.string.tp_session
                                    ToolPermissionLevel.DENY -> R.string.tp_deny
                                })
                                val selected = tool.available && level == current
                                val description = stringResource(R.string.tp_choice, title, label)
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .selectable(selected, enabled, Role.RadioButton) {
                                            if (!selected) change(key, level)
                                        }.semantics { contentDescription = description }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    RadioButton(
                                        selected, onClick = null, enabled = enabled,
                                        colors = RadioButtonDefaults.colors(
                                            unselectedColor = Accent,
                                            disabledUnselectedColor = Accent.copy(alpha = 0.45f),
                                        ),
                                    )
                                    Text(label, Modifier.weight(1f).clearAndSetSemantics {}, color = Ink)
                                }
                            }
                        }
                    }
                }
                if (failed == key) {
                    Text(
                        stringResource(R.string.tp_error),
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = Danger,
                    )
                }
            }
        }
    }
}
