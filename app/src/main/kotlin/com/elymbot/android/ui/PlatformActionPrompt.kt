package com.elymbot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import kotlinx.coroutines.delay

@Composable
internal fun PlatformActionPrompt(model: ElymBotViewModel, sessionId: String) {
    val queue = remember(model.service) { model.service.platformActionConfirmations }
    val pending by queue.collectAsStateWithLifecycle()
    val action = pending.firstOrNull { it.sessionId == sessionId } ?: return
    key(sessionId, action.id) {
        var decided by remember { mutableStateOf(false) }
        fun decide(approved: Boolean) {
            if (!decided) {
                decided = true
                if (queue.value.firstOrNull { it.sessionId == sessionId } == action) {
                    model.perform {
                        if (queue.value.firstOrNull { it.sessionId == sessionId } == action) {
                            model.service.confirmPlatformAction(
                                action.id, approved && System.currentTimeMillis() < action.expiresAtEpochMillis,
                            )
                        }
                    }
                }
            }
        }
        LaunchedEffect(action) {
            delay((action.expiresAtEpochMillis - System.currentTimeMillis()).coerceAtLeast(0L))
            decide(false)
        }
        if (!decided && action.expiresAtEpochMillis > System.currentTimeMillis()) {
            Sheet(
                stringResource(R.string.outbound_title), { decide(false) },
                maxContentHeightFraction = 0.85f, deliberateSwipe = true,
            ) {
                Text(
                    stringResource(R.string.outbound_account, platformDisplayName(action.target.channelId), action.accountId),
                    color = Ink, fontWeight = FontWeight.SemiBold,
                )
                Text(stringResource(R.string.outbound_action, action.toolName), color = Ink)
                val route = action.target
                Text(stringResource(sceneLabel(route.scene), route.conversationId), color = Ink)
                route.actorId?.let { Text(stringResource(R.string.outbound_actor, it), color = Ink) }
                route.contentId?.let { Text(stringResource(R.string.outbound_content, it), color = Ink) }
                route.threadId?.let { Text(stringResource(R.string.outbound_thread, it), color = Ink) }
                Text(action.text, color = Ink)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(stringResource(R.string.elym_cancel), { decide(false) })
                    Action(stringResource(R.string.outbound_confirm), { decide(true) }, danger = true)
                }
            }
        }
    }
}
