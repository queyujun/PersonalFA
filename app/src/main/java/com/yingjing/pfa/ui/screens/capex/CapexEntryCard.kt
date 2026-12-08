package com.yingjing.pfa.ui.screens.capex

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.CapexMetricCodes
import com.yingjing.pfa.domain.model.CapexMethod
import com.yingjing.pfa.ui.components.PaperCard
import com.yingjing.pfa.ui.theme.LocalSurfaceTokens

/** 总览页入口卡：最新快照的一句话判读 + 10Y / Token 两个关键值。 */
@Composable
fun CapexEntryCard(
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CapexEntryViewModel = hiltViewModel(),
) {
    val snapshot by viewModel.snapshot.collectAsState()
    val surface = LocalSurfaceTokens.current
    PaperCard(modifier = modifier.fillMaxWidth(), onClick = onOpen) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.capex_entry_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.capex_entry_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(R.string.capex_entry_more),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(8.dp))
            val payload = snapshot?.payload
            if (payload == null) {
                Text(
                    stringResource(R.string.capex_entry_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            val summary = payload.layers["financing"]?.summary
                ?: payload.layers["commercialization"]?.summary
            if (!summary.isNullOrBlank()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                EntryValue(
                    label = stringResource(R.string.capex_metric_dgs10),
                    value = formatCapexMetric(payload.metrics[CapexMetricCodes.DGS10]),
                    color = surface.layerEnv,
                )
                EntryValue(
                    label = stringResource(R.string.capex_metric_token_median),
                    value = formatCapexMetric(payload.metrics[CapexMetricCodes.TOKEN_MEDIAN]),
                    color = surface.layerReal,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    stringResource(R.string.capex_updated_at, payload.asOf),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when (snapshot?.method) {
                        CapexMethod.AI -> stringResource(R.string.capex_badge_ai)
                        CapexMethod.MANUAL -> stringResource(R.string.capex_badge_manual)
                        CapexMethod.REMOTE -> stringResource(R.string.capex_badge_remote)
                        CapexMethod.AUTO -> stringResource(R.string.capex_badge_auto)
                        null -> stringResource(R.string.capex_badge_auto)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EntryValue(label: String, value: String, color: androidx.compose.ui.graphics.Color) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (value.isNotBlank()) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = color)
        }
    }
}
