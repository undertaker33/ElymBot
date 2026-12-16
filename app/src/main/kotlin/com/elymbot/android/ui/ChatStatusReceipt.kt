package com.elymbot.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R

/** One local command snapshot. Missing token counts suppress the usage meter. */
data class ChatStatusReceipt(
    val text: String,
    val phase: String,
    val model: String,
    val persona: String,
    val contextUsage: String,
    val compression: String,
    val summaries: String,
    val checkpoint: String,
    val estimatedInputTokens: Int?,
    val effectiveInputWindowTokens: Int?,
)

@Composable
internal fun ChatStatusCard(messageId: String, receipt: ChatStatusReceipt) {
    var plain by rememberSaveable(messageId) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = RoundedCornerShape(14.dp),
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line),
    ) {
        Column(
            Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.elym_chat_status_title),
                    Modifier.weight(1f),
                    color = Ink,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                TextButton(onClick = { plain = !plain }) {
                    val label = if (plain) R.string.elym_chat_status_card else R.string.elym_chat_status_plain
                    Text(stringResource(label), color = Accent, fontSize = 13.sp)
                }
            }
            if (plain) {
                SelectionContainer {
                    Text(receipt.text, color = Ink, fontSize = 13.sp, lineHeight = 20.sp)
                }
            } else {
                StatusField(R.string.elym_chat_status_context, receipt.contextUsage)
                val used = receipt.estimatedInputTokens
                val window = receipt.effectiveInputWindowTokens
                if (used != null && used >= 0 && window != null && window > 0) {
                    LinearProgressIndicator(
                        progress = { (used.toFloat() / window).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = Accent,
                        trackColor = Line,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatusField(R.string.elym_chat_status_phase, receipt.phase, Modifier.weight(1f))
                    StatusField(R.string.elym_chat_status_checkpoint, receipt.checkpoint, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatusField(R.string.elym_chat_status_model, receipt.model, Modifier.weight(1f))
                    StatusField(R.string.elym_chat_status_persona, receipt.persona, Modifier.weight(1f))
                }
                StatusField(R.string.elym_chat_status_compression, receipt.compression)
                StatusField(R.string.elym_chat_status_summaries, receipt.summaries)
            }
        }
    }
}

@Composable
private fun StatusField(label: Int, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(stringResource(label), color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        Text(value, color = Ink, fontSize = 13.sp, lineHeight = 19.sp)
    }
}
