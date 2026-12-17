package com.elymbot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elymbot.android.R

@Composable
internal fun PlatformPerformanceSheet(dismiss: () -> Unit) {
    Sheet(stringResource(R.string.pa_performance), dismiss) {
        AdviceRow(R.string.pa_scenario, R.string.pa_advice, header = true)
        HorizontalDivider(color = Line)
        AdviceRow(R.string.pa_daily, R.string.pa_daily_advice)
        AdviceRow(R.string.pa_busy, R.string.pa_busy_advice)
        AdviceRow(R.string.pa_heat, R.string.pa_heat_advice)
    }
}

@Composable
private fun AdviceRow(scenario: Int, advice: Int, header: Boolean = false) {
    val weight = if (header) FontWeight.Bold else FontWeight.Normal
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(scenario), Modifier.weight(1f), color = Ink, fontWeight = weight)
        Text(stringResource(advice), Modifier.weight(2f), color = Ink, fontWeight = weight)
    }
}
