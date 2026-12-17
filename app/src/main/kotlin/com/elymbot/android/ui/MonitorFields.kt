package com.elymbot.android.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.elymbot.android.R
import com.elymbot.core.contract.*

@Composable
private fun <T> MonitorChoice(title: Int, choices: Collection<T>, label: @Composable (T) -> String): T? {
    var selected by remember(choices) { mutableStateOf(choices.singleOrNull()) }
    Text(stringResource(title), color = Ink)
    TagStrip(rememberScrollState()) {
        choices.forEach { item ->
            TagChip(label(item), selected == item) { selected = item }
        }
    }
    return selected
}

@Composable
internal fun MonitorFields(options: List<PlatformMonitorOption>, mode: ScheduledTaskMonitorMode): ScheduledTaskMonitor? {
    if (options.isEmpty()) Text(stringResource(R.string.tm_none), color = Danger)
    val option = MonitorChoice(R.string.tm_account, options) {
        stringResource(R.string.tp_account_tool, platformDisplayName(it.installation.pluginId), it.accountId)
    } ?: return null
    return key(option) {
        val check = MonitorChoice(R.string.tm_check, option.checkTools) { it }
        val action = MonitorChoice(R.string.tm_action, option.actionTools) { it }
        val source = MonitorChoice(R.string.tm_source, option.sourceScenes) { stringResource(sceneLabel(it), "").trim() }
        var actor by remember { mutableStateOf("") }
        var sourceId by remember { mutableStateOf("") }
        Field(stringResource(R.string.tm_author), actor, { actor = it })
        Field(stringResource(R.string.tm_source_id), sourceId, { sourceId = it })
        val target = MonitorChoice(R.string.tm_target, option.targetScenes) { stringResource(sceneLabel(it), "").trim() }
        var destination by remember(target) { mutableStateOf("") }
        var content by remember(target) { mutableStateOf("") }
        var thread by remember(target) { mutableStateOf("") }
        var mention by remember(target) { mutableStateOf("") }
        Field(stringResource(R.string.tm_destination), destination, { destination = it })
        if (target == PlatformMessageScene.COMMENT || target == PlatformMessageScene.DISCUSSION) {
            Field(stringResource(R.string.tm_content), content, { content = it })
            Field(stringResource(R.string.tm_thread), thread, { thread = it })
        }
        Field(stringResource(R.string.tm_mention), mention, { mention = it })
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
