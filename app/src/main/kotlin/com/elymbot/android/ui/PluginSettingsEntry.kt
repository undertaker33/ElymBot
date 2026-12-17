package com.elymbot.android.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R

@Composable
internal fun PluginSettingsEntry(
    model: ElymBotViewModel,
    sessionId: String,
    pluginId: String,
    title: String,
    enabled: Boolean,
) {
    val service = model.service
    val configuration by remember(service, sessionId, pluginId) {
        service.pluginConfiguration(sessionId, pluginId)
    }.collectAsStateWithLifecycle(null)
    val platform by remember(service, sessionId, pluginId) {
        service.platformAccountSettings(sessionId, pluginId)
    }.collectAsStateWithLifecycle(null)
    val live = platform
    if (live != null && pluginId != QqPluginId && live.supportedAccountTypes.isNotEmpty()) {
        var open by remember(live.installation) { mutableStateOf(false) }
        ListRow(stringResource(R.string.pa_settings), R.drawable.elym_platform, { open = true }, enabled = enabled)
        if (open) {
            PlatformAccountSheet(model, sessionId, pluginId, title, stringResource(live.runtime.phase.platformLabel), true) {
                open = false
            }
        }
    }
    configuration?.let { config ->
        config.fields.forEach { field ->
            key(config.installation, field.key, field.configured) {
                val label = field.key.replace('_', ' ')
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
                        input = ""
                        model.perform {
                            try {
                                when (val result = service.updatePluginConfiguration(sessionId, config.installation, field.key, value)) {
                                    PlatformUiActionResult.Completed -> close()
                                    is PlatformUiActionResult.Rejected -> failure = result.reason.label
                                }
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
                ListRow(
                    label, R.drawable.elym_lock,
                    { input = field.value.orEmpty(); editing = true },
                    badge = stringResource(if (field.configured) R.string.pc_set else R.string.pc_missing),
                    enabled = enabled && !busy,
                )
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
        }
    }
}
