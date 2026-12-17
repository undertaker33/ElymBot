package com.elymbot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.elymbot.android.R
import com.elymbot.core.contract.*

@Composable
internal fun MonitorGroup(title: Int?, content: @Composable () -> Unit) {
    if (title == null) content() else Section(stringResource(title)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun <T> MonitorChoice(
    title: Int,
    choices: Collection<T>,
    selected: MutableState<T?>,
    label: @Composable (T) -> String,
) {
    Text(stringResource(title), color = Ink)
    TagStrip(rememberScrollState()) {
        choices.forEach { item ->
            TagChip(label(item), selected.value == item) { selected.value = item }
        }
    }
}

@Composable
internal fun MonitorFields(
    options: List<PlatformMonitorOption>,
    mode: ScheduledTaskMonitorMode,
    schedule: @Composable () -> Unit,
): ScheduledTaskMonitor? {
    val account = remember(options) { mutableStateOf(options.singleOrNull()) }
    MonitorGroup(R.string.tm_origin) {
        if (options.isEmpty()) Text(stringResource(R.string.tm_none), color = Danger)
        else MonitorChoice(R.string.tm_account, options, account) {
            stringResource(R.string.tp_account_tool, platformDisplayName(it.installation.pluginId), it.accountId)
        }
    }
    val option = account.value ?: return null
    return key(option) {
        val checks = remember { mutableStateOf(option.checkTools.singleOrNull()) }
        val actions = remember { mutableStateOf(option.actionTools.singleOrNull()) }
        val sources = remember { mutableStateOf(option.sourceScenes.singleOrNull()) }
        val targets = remember { mutableStateOf(option.targetScenes.singleOrNull()) }
        var actor by remember { mutableStateOf("") }
        var sourceId by remember { mutableStateOf("") }
        MonitorGroup(R.string.tm_trigger) {
            MonitorChoice(R.string.tm_source, option.sourceScenes, sources) { stringResource(sceneLabel(it), "").trim() }
            Field(stringResource(R.string.tm_author), actor, { actor = it })
            Field(stringResource(R.string.tm_source_id), sourceId, { sourceId = it })
            MonitorChoice(R.string.tm_check, option.checkTools, checks) { it }
        }
        schedule()
        val source = sources.value
        val target = targets.value
        val check = checks.value
        val action = actions.value
        var destination by remember(target) { mutableStateOf("") }
        var content by remember(target) { mutableStateOf("") }
        var thread by remember(target) { mutableStateOf("") }
        var mention by remember(target) { mutableStateOf("") }
        MonitorGroup(R.string.tm_execution) {
            MonitorChoice(R.string.tm_action, option.actionTools, actions) { it }
            MonitorChoice(R.string.tm_target, option.targetScenes, targets) { stringResource(sceneLabel(it), "").trim() }
            Field(stringResource(R.string.tm_destination), destination, { destination = it })
            if (target == PlatformMessageScene.COMMENT || target == PlatformMessageScene.DISCUSSION) {
                Field(stringResource(R.string.tm_content), content, { content = it })
                Field(stringResource(R.string.tm_thread), thread, { thread = it })
            }
            Field(stringResource(R.string.tm_mention), mention, { mention = it })
        }
        if (source == null || target == null || action == null || check == null ||
            actor.isBlank() || destination.isBlank() || sourceId.isBlank()
        ) null else {
            val route = MessageRoute(
                option.channelId, sourceId.trim(), option.accountId, actor.trim(), option.installation, source,
            )
            val destinationRoute = MessageRoute(
                option.channelId, destination.trim(), option.accountId,
                installationIdentity = option.installation, scene = target,
                contentId = content.trim().ifBlank { null }, threadId = thread.trim().ifBlank { null },
            )
            ScheduledTaskMonitor(
                route,
                ScheduledTaskToolGrant(option.installation, check, option.accountId),
                ScheduledTaskToolGrant(option.installation, action, option.accountId),
                mode,
                ScheduledTaskTarget(option.installation, destinationRoute, mentionAccountId = mention.trim().ifBlank { null }),
            )
        }
    }
}
