package com.elymbot.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.PlatformMessageScene
import kotlinx.coroutines.CancellationException

internal data class ManualReplySelection(val messageId: String, val target: MessageReference)

@Composable
internal fun ManualReplyEntry(
    service: ElymBotUiService,
    sessionId: String,
    messageId: String,
    open: (ManualReplySelection) -> Unit,
) {
    val target by remember(service, sessionId, messageId) {
        service.manualReplyTarget(sessionId, messageId)
    }.collectAsStateWithLifecycle(null)
    target?.let { reference ->
        Text(reference.destination(), color = Muted)
        val action = if (reference.route.installationIdentity?.pluginId == QqPluginId) {
            R.string.qq_reply_hosting
        } else R.string.mr_reply
        Action(stringResource(action), { open(ManualReplySelection(messageId, reference)) })
    }
}

@Composable
private fun MessageReference.destination(): String {
    if (route.installationIdentity?.pluginId == WechatPluginId) return stringResource(R.string.wx_self)
    val location = listOfNotNull(
        route.channelId, route.accountId, route.conversationId, route.actorId,
        route.contentId, route.threadId, rootMessageId, parentMessageId, messageId,
    ).joinToString(" · ")
    return stringResource(sceneLabel(route.scene), location)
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
    val service = model.service
    val live by remember(service, sessionId, selection) {
        service.manualReplyTarget(sessionId, selection.messageId)
    }.collectAsStateWithLifecycle(selection.target)
    var text by remember(selection) { mutableStateOf("") }
    var busy by remember(selection) { mutableStateOf(false) }
    var failure by remember(selection) { mutableStateOf<Int?>(null) }
    var unknown by remember(selection) { mutableStateOf(false) }
    val valid = live == selection.target
    val wechat = selection.target.route.installationIdentity?.pluginId == WechatPluginId
    var photo by remember(sessionId, selection) { mutableStateOf<Uri?>(null) }
    val canEdit = !busy && valid && !unknown
    Sheet(stringResource(R.string.mr_reply), dismiss, canDismiss = !busy, maxContentHeightFraction = 0.85f) {
        Text(selection.target.destination(), color = Ink)
        if (!wechat) {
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
        }
        if (wechat) key(sessionId, selection) {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                if (uri != null && canEdit && text.isBlank()) photo = uri
            }
            photo?.let { uri ->
                rememberBitmap(uri, 480)?.let {
                    Image(it, stringResource(R.string.wx_selected), Modifier.heightIn(max = 180.dp))
                }
                Action(stringResource(R.string.wx_clear), { photo = null }, enabled = canEdit)
            }
            Action(stringResource(if (photo == null) R.string.wx_photo else R.string.wx_replace), {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, enabled = canEdit && text.isBlank())
        }
        if (photo == null) Field(stringResource(R.string.mr_text), text, { if (canEdit) text = it }, multiline = true)
        when {
            unknown -> Text(stringResource(R.string.mr_unknown), color = Danger)
            !valid -> Text(stringResource(R.string.mr_changed), color = Danger)
            else -> failure?.let { Text(stringResource(it), color = Danger) }
        }
        Action(stringResource(R.string.mr_send), {
            val image = photo
            if (!busy && valid && !unknown && (image != null || text.isNotBlank())) {
                busy = true
                failure = null
                val body = text.trim()
                model.perform {
                    try {
                        val result = if (image == null) {
                            service.sendManualReply(sessionId, selection.messageId, selection.target, body)
                        } else {
                            service.sendManualImageReply(sessionId, selection.messageId, selection.target, image)
                        }
                        when (result) {
                            PlatformUiActionResult.Completed -> dismiss()
                            is PlatformUiActionResult.Rejected -> failure = if (wechat) R.string.wx_send_failed else result.reason.label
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
        }, enabled = canEdit && (photo != null || text.isNotBlank()), primary = true)
        Action(stringResource(R.string.elym_cancel), dismiss, enabled = !busy)
    }
}
