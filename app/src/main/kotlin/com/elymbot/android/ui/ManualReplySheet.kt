package com.elymbot.android.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.PlatformMessageScene
import kotlinx.coroutines.CancellationException

internal data class ManualReplySelection(
    val messageId: String,
    val target: MessageReference,
    val preview: String = "",
)

@Composable
internal fun ManualReplyEntry(
    reference: MessageReference,
    messageId: String,
    open: (ManualReplySelection) -> Unit,
) {
    if (reference.route.installationIdentity?.pluginId == WechatPluginId) return
    Text(reference.destination(), color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val action = if (reference.route.installationIdentity?.pluginId == QqPluginId) {
        R.string.qq_reply_hosting
    } else R.string.mr_reply
    Action(stringResource(action), { open(ManualReplySelection(messageId, reference)) })
}

@Composable
private fun MessageReference.destination(): String =
    replyDestination(route.installationIdentity?.pluginId ?: route.channelId, route.scene)

@Composable
internal fun replyDestination(pluginId: String, scene: PlatformMessageScene): String {
    val platform = when (pluginId) {
        QqPluginId, BotPluginId, WechatPluginId -> platformDisplayName(pluginId)
        else -> LocalDynamicPlatformNames.current[pluginId]?.trim()?.takeIf { it.isNotEmpty() && it != pluginId }
            ?: stringResource(R.string.mr_external_platform)
    }
    if (scene == PlatformMessageScene.UNSPECIFIED) return platform
    return stringResource(R.string.mr_destination, platform, stringResource(sceneLabel(scene), "").trim())
}

internal fun sceneLabel(scene: PlatformMessageScene) = when (scene) {
    PlatformMessageScene.PRIVATE -> R.string.mr_private
    PlatformMessageScene.GROUP -> R.string.mr_group
    PlatformMessageScene.CHANNEL -> R.string.mr_channel
    PlatformMessageScene.CONTENT -> R.string.mr_content
    PlatformMessageScene.COMMENT -> R.string.mr_comment
    PlatformMessageScene.DISCUSSION -> R.string.mr_discussion
    PlatformMessageScene.UNSPECIFIED -> R.string.mr_other
}

@Composable
internal fun ManualReplySheet(
    model: ElymBotViewModel,
    sessionId: String,
    selection: ManualReplySelection,
    dismiss: () -> Unit,
) {
    if (selection.target.route.installationIdentity?.pluginId == WechatPluginId) return
    val service = model.service
    val live by remember(service, sessionId, selection) {
        service.manualReplyTarget(sessionId, selection.messageId)
    }.collectAsStateWithLifecycle(selection.target)
    var text by remember(selection) { mutableStateOf("") }
    var busy by remember(selection) { mutableStateOf(false) }
    var failure by remember(selection) { mutableStateOf<Int?>(null) }
    var unknown by remember(selection) { mutableStateOf(false) }
    val valid = live == selection.target
    val canEdit = !busy && valid && !unknown
    Sheet(stringResource(R.string.mr_reply), dismiss, canDismiss = !busy, maxContentHeightFraction = 0.85f) {
        Text(selection.target.destination(), color = Ink)
        if (selection.preview.isNotBlank()) {
            Text(selection.preview, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val hosting by remember(service, sessionId, selection) {
            service.platformConversationHosting(sessionId, selection.messageId)
        }.collectAsStateWithLifecycle(null)
        hosting?.let { state ->
            var now by remember(state.pausedUntil) { mutableLongStateOf(System.currentTimeMillis()) }
            val until = state.pausedUntil
            val paused = until != null && until > now
            LaunchedEffect(until) {
                if (until != null && until > now) {
                    kotlinx.coroutines.delay(until - now)
                    now = System.currentTimeMillis()
                }
            }
            if (paused && until != null) {
                val end = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(until))
                Text(stringResource(R.string.pc_paused, end), color = Muted)
            } else if (state.firstUnansweredAt != null) {
                Text(stringResource(R.string.pc_waiting), color = Muted)
            }
            Action(stringResource(if (paused) R.string.pc_resume else R.string.pc_takeover), {
                if (!busy && valid) {
                    busy = true
                    failure = null
                    model.perform {
                        try {
                            val result = service.setPlatformConversationPaused(sessionId, selection.messageId, !paused)
                            failure = (result as? PlatformUiActionResult.Rejected)?.reason?.label
                        } finally {
                            busy = false
                        }
                    }
                }
            }, enabled = !busy && valid && !unknown)
        }
        Field(stringResource(R.string.mr_text), text, { if (canEdit) text = it }, multiline = true)
        when {
            unknown -> Text(stringResource(R.string.mr_unknown), color = Danger)
            !valid -> Text(stringResource(R.string.mr_changed), color = Danger)
            else -> failure?.let { Text(stringResource(it), color = Danger) }
        }
        Action(stringResource(R.string.mr_send), {
            if (!busy && valid && !unknown && text.isNotBlank()) {
                busy = true
                failure = null
                val body = text.trim()
                model.perform {
                    try {
                        val result = service.sendManualReply(sessionId, selection.messageId, selection.target, body)
                        when (result) {
                            PlatformUiActionResult.Completed -> dismiss()
                            is PlatformUiActionResult.Rejected -> failure = result.reason.label
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        unknown = true
                    } finally {
                        busy = false
                    }
                }
            }
        }, enabled = canEdit && text.isNotBlank(), primary = true)
        Action(stringResource(R.string.elym_cancel), dismiss, enabled = !busy)
    }
}
