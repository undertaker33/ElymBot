package com.elymbot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elymbot.android.R

@Composable
internal fun PlatformPerformanceSheet(dismiss: () -> Unit) {
    Sheet(stringResource(R.string.pa_performance), dismiss) {
        AdviceRow(
            stringResource(R.string.pa_processor),
            stringResource(R.string.pa_memory),
            stringResource(R.string.pa_simultaneous),
            header = true,
        )
        HorizontalDivider(color = Line)
        PlatformRecommendation(R.string.pa_chip_6_gen_1, 6, 1)
        PlatformRecommendation(R.string.pa_chip_7_plus_gen_2, 8, 2)
        PlatformRecommendation(R.string.pa_chip_8_gen_2, 12, 3)
        PlatformRecommendation(R.string.pa_chip_8_elite_gen_5, 16, 6)
    }
}

@Composable
private fun PlatformRecommendation(processor: Int, memoryGb: Int, count: Int) {
    AdviceRow(
        stringResource(processor),
        stringResource(R.string.pa_memory_gb, memoryGb),
        pluralStringResource(R.plurals.pa_platform_count, count, count),
    )
}

@Composable
private fun AdviceRow(processor: String, memory: String, platforms: String, header: Boolean = false) {
    val weight = if (header) FontWeight.Bold else FontWeight.Normal
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(processor, Modifier.weight(1.65f), color = Ink, fontWeight = weight, fontSize = 13.sp, lineHeight = 18.sp)
        Text(memory, Modifier.weight(0.85f), color = Ink, fontWeight = weight, fontSize = 13.sp,
            lineHeight = 18.sp, textAlign = TextAlign.Center)
        Text(platforms, Modifier.weight(1.25f), color = Ink, fontWeight = weight, fontSize = 13.sp,
            lineHeight = 18.sp, textAlign = TextAlign.End)
    }
}
