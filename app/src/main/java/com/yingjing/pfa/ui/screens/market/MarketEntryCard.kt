package com.yingjing.pfa.ui.screens.market

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.FearIndexId
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MarketLayer
import com.yingjing.pfa.domain.usecase.FearIndexStats
import com.yingjing.pfa.domain.usecase.MacroStats
import com.yingjing.pfa.ui.components.PaperCard
import com.yingjing.pfa.ui.screens.sentiment.FearFormat
import com.yingjing.pfa.ui.screens.sentiment.LevelPill
import com.yingjing.pfa.ui.screens.sentiment.compositeLabelRes
import com.yingjing.pfa.ui.theme.LocalSurfaceTokens
import kotlin.math.roundToInt

/**
 * 总览页「市场状态」入口卡：四层温度一览，点击进入四层仪表盘。
 * 只读缓存；首次进入总览时按新鲜度窗口后台补一次数据（失败静默，不打扰总览）。
 */
@Composable
fun MarketEntryCard(
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MarketDashboardViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val surface = LocalSurfaceTokens.current
    val envColor = surface.layerEnv
    val realColor = surface.layerReal
    val sentColor = surface.layerSent
    val trendColor = surface.layerTrend

    LaunchedEffect(Unit) { viewModel.refreshIfStale() }

    PaperCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onOpen,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.mkt_entry_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.mkt_entry_more),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            val envScore = state.envScore?.score
            val realScore = state.realScore?.score
            val sentScore = state.sentimentScore
            if (envScore == null && realScore == null && sentScore == null && state.trend.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (state.refreshing) stringResource(R.string.mkt_loading_first) else stringResource(R.string.mkt_entry_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            Spacer(Modifier.height(6.dp))
            EntryRow(
                label = stringResource(R.string.mkt_layer_env_short),
                value = envScore?.roundToInt()?.toString() ?: "—",
                stateText = envScore?.let { stringResource(MacroStats.environmentStateRes(it)) },
                color = envColor,
                percent = envScore ?: 0.0,
            )
            EntryRow(
                label = stringResource(R.string.mkt_layer_real_short),
                value = realScore?.roundToInt()?.toString() ?: "—",
                stateText = realScore?.let { stringResource(MacroStats.realStateRes(it)) },
                color = realColor,
                percent = realScore ?: 0.0,
            )
            EntryRow(
                label = stringResource(R.string.mkt_layer_sent_short),
                value = sentScore?.roundToInt()?.toString() ?: "—",
                stateText = sentScore?.let {
                    stringResource(FearIndexStats.levelForComposite(it).compositeLabelRes())
                },
                color = sentColor,
                percent = sentScore ?: 0.0,
            )
            EntryRow(
                label = stringResource(R.string.mkt_layer_trend_short),
                value = if (state.trend.isEmpty()) "—" else "${state.trendAbove}/${state.trendTotal}",
                stateText = if (state.trend.isEmpty()) null else stringResource(MacroStats.trendStateRes(state.trendAbove, state.trendTotal)),
                color = trendColor,
                percent = if (state.trendTotal == 0) 0.0 else state.trendAbove * 100.0 / state.trendTotal,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                state.asOfDay?.let {
                    Text(
                        stringResource(R.string.fear_updated_at, FearFormat.day(it)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(
                        R.string.mkt_entry_count,
                        MacroIndicatorId.entries.size,
                        FearIndexId.entries.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EntryRow(
    label: String,
    value: String,
    stateText: String?,
    color: Color,
    percent: Double,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
        Column(Modifier.weight(1f)) {
            LayerTrack(percent, color)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Black,
            modifier = Modifier.width(40.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
        if (stateText != null) {
            LevelPill(stateText, color)
        } else {
            Spacer(Modifier.width(48.dp))
        }
    }
}
