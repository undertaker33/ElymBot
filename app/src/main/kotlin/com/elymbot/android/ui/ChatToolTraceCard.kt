package com.elymbot.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import kotlinx.coroutines.CancellationException

@Composable
internal fun ChatToolTraceCard(
    sessionId: String,
    messageId: String,
    trace: ChatToolTrace,
    readPreview: suspend (String, String) -> String?,
) {
    var expanded by rememberSaveable(sessionId, messageId) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = RoundedCornerShape(14.dp),
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().toggleable(expanded) { expanded = it }
                    .heightIn(min = 48.dp).padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (trace.state == ChatToolTraceState.Running) TypingDots()
                Text(
                    trace.title.ifBlank { stringResource(R.string.trace_title) },
                    Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                )
                TraceBadge(trace.state)
                val tint = Muted
                Canvas(Modifier.size(14.dp)) {
                    val dy = size.height * if (expanded) -0.18f else 0.18f
                    val tip = Offset(center.x, center.y + dy)
                    for (x in listOf(0.12f, 0.88f)) {
                        drawLine(tint, Offset(size.width * x, center.y - dy), tip, 1.6.dp.toPx())
                    }
                }
            }
            if (expanded) trace.steps.forEach { step ->
                key(sessionId, messageId, step.id) {
                    Column(
                        Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(step.toolName, Modifier.weight(1f), color = Ink, fontSize = 14.sp)
                            TraceBadge(step.state)
                        }
                        step.argumentsSummary?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                it, Modifier.fillMaxWidth().background(Soft, RoundedCornerShape(8.dp)).padding(8.dp),
                                color = Ink, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                            )
                        }
                        step.resultSummary?.takeIf { it.isNotBlank() }?.let {
                            Text(it, color = Ink, fontSize = 14.sp)
                        }
                        step.artifactRefId?.takeIf { it.isNotBlank() }?.let { ref ->
                            key(ref) { TraceArtifact { readPreview(sessionId, ref) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TraceBadge(state: ChatToolTraceState) {
    val (label, tint) = when (state) {
        ChatToolTraceState.Running -> R.string.trace_running to Accent
        ChatToolTraceState.Paused -> R.string.trace_paused to Muted
        ChatToolTraceState.Succeeded -> R.string.trace_success to Ink
        ChatToolTraceState.Failed -> R.string.trace_failed to Danger
    }
    Text(
        stringResource(label),
        Modifier.background(tint.copy(alpha = 0.1f), RoundedCornerShape(12.dp)).padding(8.dp, 3.dp),
        color = tint, fontSize = 12.sp,
    )
}

@Composable
private fun TraceArtifact(read: suspend () -> String?) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) {
        Text(stringResource(if (open) R.string.trace_hide else R.string.trace_read), color = Accent)
    }
    if (open) {
        val preview by produceState<String?>(null) {
            value = try {
                read().orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ""
            }
        }
        val text = preview
        when {
            text == null -> TypingDots()
            text.isBlank() -> Text(stringResource(R.string.trace_unavailable), color = Danger)
            else -> SelectionContainer { Text(text, color = Ink, fontSize = 14.sp) }
        }
    }
}