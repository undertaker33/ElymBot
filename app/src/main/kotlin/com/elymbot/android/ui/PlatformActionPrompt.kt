package com.elymbot.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.data.MaterialOperation
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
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

private fun MaterialOperation.labelRes(): Int = when (this) {
    MaterialOperation.READ -> R.string.ms_op_read
    MaterialOperation.CREATE_FILE -> R.string.ms_op_create_file
    MaterialOperation.CREATE_DIRECTORY -> R.string.ms_op_create_dir
    MaterialOperation.MODIFY -> R.string.ms_op_modify
    MaterialOperation.MOVE -> R.string.ms_op_move
    MaterialOperation.RENAME -> R.string.ms_op_rename
    MaterialOperation.DELETE -> R.string.ms_op_delete
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FileOperationPrompt(model: ElymBotViewModel, sessionId: String) {
    val queue = remember(model.service) { model.service.fileOperationConfirmations }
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
                            model.service.confirmFileOperation(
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
            val isDanger = action.operation == MaterialOperation.DELETE || action.operation == MaterialOperation.MODIFY
            Sheet(
                title = stringResource(R.string.ms_op_confirm_title),
                onDismiss = { decide(false) },
                maxContentHeightFraction = 0.85f,
                deliberateSwipe = true,
            ) {
                Text(
                    text = stringResource(action.operation.labelRes()),
                    color = Ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("file_op_prompt_kind"),
                )
                Text(
                    text = stringResource(R.string.ms_op_source, action.sourcePath),
                    color = Ink,
                    fontSize = 14.sp,
                )
                action.destinationPath?.takeIf { it.isNotBlank() }?.let { dest ->
                    Text(
                        text = stringResource(R.string.ms_op_destination, dest),
                        color = Ink,
                        fontSize = 14.sp,
                    )
                }
                action.contentPreview?.takeIf { it.isNotEmpty() }?.let { preview ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = PaperTop,
                        border = BorderStroke(1.dp, Line),
                    ) {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (action.contentTruncated) {
                                Badge(stringResource(R.string.ms_preview_truncated))
                            }
                            Text(
                                text = preview,
                                color = Ink,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(stringResource(R.string.elym_cancel), { decide(false) })
                    Action(
                        label = stringResource(R.string.ms_op_confirm_action),
                        onClick = { decide(true) },
                        primary = !isDanger,
                        danger = isDanger,
                    )
                }
            }
        }
    }
}
