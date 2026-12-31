package com.elymbot.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.core.contract.PluginConfigurationField
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R

@Composable
internal fun PluginSettingsEntry(
    model: ElymBotViewModel,
    sessionId: String,
    pluginId: String,
    enabled: Boolean,
    onConfigure: () -> Unit,
) {
    if (pluginId == WechatPluginId || pluginId == BotPluginId || pluginId == QrBotPluginId) return
    if (pluginId in LocalCommunityAccounts.current) {
        ListRow(stringResource(R.string.pa_settings), R.drawable.elym_platform, onConfigure, enabled = enabled)
        return
    }
    val service = model.service
    val configuration = pluginConfigurationState(model, sessionId, pluginId)
    val platform by remember(service, sessionId, pluginId) {
        service.platformAccountSettings(sessionId, pluginId)
    }.collectAsStateWithLifecycle(null)
    val live = platform
    if (live != null && live.installation in LocalGenericAccounts.current &&
        pluginId != QqPluginId && live.supportedAccountTypes.isNotEmpty()
    ) {
        var open by remember(live.installation) { mutableStateOf(false) }
        ListRow(stringResource(R.string.pa_settings), R.drawable.elym_platform, { open = true }, enabled = enabled)
        if (open) {
            PlatformAccountSheet(model, sessionId, pluginId) {
                open = false
            }
        }
    }
    configuration?.let { config ->
        ListRow(
            config.configurationTitle(), R.drawable.elym_sliders, onConfigure,
            subtitle = stringResource(config.statusLabel), enabled = enabled,
        )
    }
}

@Composable
internal fun pluginConfigurationState(
    model: ElymBotViewModel,
    sessionId: String?,
    pluginId: String,
): PluginConfigurationUiState? {
    if (sessionId == null) return null
    return key(model.service, sessionId, pluginId) {
        val state by remember { model.service.pluginConfiguration(sessionId, pluginId) }.collectAsStateWithLifecycle(null)
        state?.takeIf { it.installation.pluginId == pluginId && it.fields.isNotEmpty() }
    }
}

private val PluginConfigurationUiState.statusLabel: Int
    get() = when {
        fields.any { it.secret && !it.configured } -> R.string.pc_missing_key
        fields.any { !it.configured } -> R.string.pc_missing
        else -> R.string.pc_set
    }

@Composable
internal fun PluginConfigurationUiState.configurationTitle(): String =
    stringResource(R.string.pc_title, pluginName(installation.pluginId))

@Composable
internal fun PluginConfigurationUiState.configurationSummary(): String {
    val separator = stringResource(R.string.pc_separator)
    val tools = toolIds.joinToString(separator) { toolNames[it] ?: it }
    return tools.ifBlank { stringResource(statusLabel) }
}

@Composable
internal fun PluginConfigurationPage(
    model: ElymBotViewModel,
    pluginId: String,
    sessionId: String?,
    current: Boolean,
    back: () -> Unit,
) {
    val config = pluginConfigurationState(model, sessionId, pluginId)
    val saving = remember(config?.installation) { mutableStateOf(false) }
    BackHandler(enabled = saving.value) {}
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), { if (!saving.value) back() })
            Text(
                config?.configurationTitle() ?: stringResource(R.string.pc_title, pluginName(pluginId)),
                Modifier.semantics { heading() }, color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp,
            )
        }
        if (config == null || sessionId == null) {
            EmptyMessage(stringResource(R.string.tp_unavailable), R.drawable.elym_plugin)
            return@Column
        }
        key(sessionId, config.installation) {
            Column(
                Modifier.fillMaxWidth().then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
            ) {
                config.fields.forEach { field ->
                    key(field.key, field.configured) {
                        ConfigurationFieldCard(model, sessionId, config, field, current && !saving.value) {
                            saving.value = it
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigurationFieldCard(
    model: ElymBotViewModel,
    sessionId: String,
    config: PluginConfigurationUiState,
    field: PluginConfigurationField,
    enabled: Boolean,
    onSaving: (Boolean) -> Unit,
) {
    val service = model.service
    val label = if (field.secret && config.fields.size == 1) stringResource(R.string.pc_api_key) else field.key.replace('_', ' ')
    var revision by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Int?>(null) }
    var removing by remember { mutableStateOf(false) }
    fun close() {
        input = ""
        failure = null
        editing = false
        removing = false
    }
    fun save(value: String) {
        if (!busy) {
            busy = true
            revision++
            onSaving(true)
            input = ""
            model.perform {
                try {
                    when (val result = service.updatePluginConfiguration(sessionId, config.installation, field.key, value)) {
                        PlatformUiActionResult.Completed -> close()
                        is PlatformUiActionResult.Rejected -> failure = result.reason.label
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failure = R.string.pc_failed
                } finally {
                    busy = false
                    onSaving(false)
                }
            }
        }
    }
    val provider = field.key.substringBeforeLast("_key", "").removeSuffix("_api")
        .takeIf { field.secret && it.isNotBlank() && it != "api" }
    Section(provider?.replaceFirstChar { it.titlecase() } ?: pluginName(config.installation.pluginId)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Badge(stringResource(when {
                    field.configured -> R.string.pc_set
                    field.secret -> R.string.pc_missing_key
                    else -> R.string.pc_missing
                }), field.configured)
            }
            if (!field.secret) Box(
                Modifier.fillMaxWidth().heightIn(min = 49.dp).border(1.dp, Line, RoundedCornerShape(17.dp)).padding(14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    if (field.value == null) stringResource(if (field.configured) R.string.pc_set else R.string.pc_missing)
                    else field.value.orEmpty(),
                    color = Muted, fontSize = 13.sp,
                )
            }
            Action(
                stringResource(when {
                    !field.secret -> R.string.elym_config
                    field.configured -> R.string.pc_replace_key
                    else -> R.string.pc_set_key
                }),
                { input = if (field.secret) "" else field.value.orEmpty(); editing = true },
                primary = true, enabled = enabled && !busy,
            )
        }
    }
    if (field.secret && config.fields.size == 1 && (config.supportsUsage || config.installation.pluginId == "web-search")) {
        key(revision, config.supportsUsage) {
            PluginUsageActions(
                enabled = enabled && !busy,
                supportsUsage = config.supportsUsage,
                configured = field.configured,
                webTools = if (config.installation.pluginId == "web-search") config.toolIds else emptyList(),
                configure = { input = ""; editing = true },
            ) { service.queryPluginUsage(sessionId, config.installation) }
        }
    }
    if (editing) {
        Sheet(label, ::close, canDismiss = !busy, maxContentHeightFraction = 0.8f) {
            Field(label, input, { if (!busy) input = it }, password = field.secret)
            failure?.let { Text(stringResource(it), color = Danger) }
            Action(stringResource(R.string.elym_save), { save(input.trim()) }, primary = true,
                enabled = enabled && !busy && input.isNotBlank())
            if (field.configured) {
                Action(stringResource(R.string.pc_clear), { removing = true }, enabled = enabled && !busy, danger = true)
            }
            Action(stringResource(R.string.elym_cancel), ::close, enabled = !busy)
        }
    }
    if (removing) {
        ElymDialog(
            onDismissRequest = { removing = false }, title = stringResource(R.string.pc_clear),
            message = label, confirmLabel = stringResource(R.string.pc_clear),
            onConfirm = { removing = false; save("") }, confirmDanger = true,
            dismissLabel = stringResource(R.string.elym_cancel), onDismissAction = { removing = false },
        )
    }
}
