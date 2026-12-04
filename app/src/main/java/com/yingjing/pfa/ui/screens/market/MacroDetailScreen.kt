package com.yingjing.pfa.ui.screens.market

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.CompositeRole
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.ReferenceLine
import com.yingjing.pfa.domain.repository.MacroRefreshOutcome
import com.yingjing.pfa.domain.repository.MacroRefreshResult
import com.yingjing.pfa.domain.usecase.MacroComponent
import com.yingjing.pfa.domain.usecase.MacroDetailContent
import com.yingjing.pfa.domain.usecase.MacroPosition
import com.yingjing.pfa.domain.usecase.MacroRange
import com.yingjing.pfa.domain.usecase.MacroWindow
import com.yingjing.pfa.ui.components.GlassCard
import com.yingjing.pfa.ui.components.MoneyText
import com.yingjing.pfa.ui.screens.sentiment.ChangeText
import com.yingjing.pfa.ui.screens.sentiment.FearFormat
import com.yingjing.pfa.ui.screens.sentiment.LevelPill
import com.yingjing.pfa.ui.screens.sentiment.PercentileTrack
import com.yingjing.pfa.ui.screens.sentiment.Sparkline
import com.yingjing.pfa.ui.theme.LocalSemanticColors
import com.yingjing.pfa.ui.theme.SemanticColors
import com.yingjing.pfa.ui.theme.LocalMarketTokens
import com.yingjing.pfa.ui.theme.MarketBackground
import com.yingjing.pfa.ui.theme.MarketTheme
import com.yingjing.pfa.ui.theme.MarketTokens

/** 单个宏观指标详情：默认 5 年，可切 1 年 / 全部；铜金比与粮食篮子带分项。 */
@Composable
fun MacroDetailScreen(
    onBack: () -> Unit,
    viewModel: MacroDetailViewModel = hiltViewModel(),
) {
    MarketTheme {
        MacroDetailContent(onBack, viewModel)
    }
}

@Composable
private fun MacroDetailContent(
    onBack: () -> Unit,
    viewModel: MacroDetailViewModel,
) {
    val state by viewModel.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val title = state.id?.let { stringResource(it.nameRes) } ?: stringResource(R.string.mkt_title)

    LaunchedEffect(Unit) { viewModel.refreshIfStale() }
    LaunchedEffect(viewModel) {
        viewModel.refreshEvents.collect { snackbar.showSnackbar(macroRefreshMessage(context, it)) }
    }

    MarketBackground {
        Column(Modifier.fillMaxSize()) {
            MarketTopBar(title, state.refreshing, onBack, viewModel::refreshNow)
            if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            val content = state.content
            when {
                !state.loaded -> MacroCenterMessage(stringResource(R.string.common_loading), loading = true)
                content == null && state.refreshing -> MacroCenterMessage(stringResource(R.string.mkt_loading_first), loading = true)
                content == null -> MacroEmptyState(onRetry = viewModel::refreshNow)
                else -> MacroDetailBody(content, state.stale, viewModel::selectRange)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun MacroDetailBody(
    content: MacroDetailContent,
    stale: Boolean,
    onRange: (MacroRange) -> Unit,
) {
    val semantic = LocalSemanticColors.current
    val market = LocalMarketTokens.current
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        HeaderCard(content, stale, semantic, market)
        PositionCard(content, semantic)
        ChartCard(content, onRange, semantic, market)
        if (content.components.isNotEmpty()) ComponentsCard(content, semantic, market)
        StatsCard(content)
        ExplainCard(content)
        Text(
            stringResource(content.id.sourceRes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 24.dp),
        )
    }
}

@Composable
private fun HeaderCard(content: MacroDetailContent, stale: Boolean, semantic: SemanticColors, market: MarketTokens) {
    val s = content.summary
    val id = content.id
    val state = macroStateText(s)
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(id.nameRes), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(id.subtitleRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    if (state != null) LevelPill(state, macroStateColor(s, semantic, market))
                    if (stale) {
                        Spacer(Modifier.height(4.dp))
                        LevelPill(stringResource(R.string.mkt_stale_badge), MaterialTheme.colorScheme.error)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                MoneyText(
                    macroValueText(s),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Serif,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.padding(bottom = 4.dp)) {
                    if (id == MacroIndicatorId.HASH_RATE) {
                        Text(
                            stringResource(R.string.mkt_yoy, FearFormat.signedPct(s.yoy ?: 0.0)),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )
                    } else {
                        ChangeText(s.change, s.changePct, id.decimals)
                    }
                    Text(
                        stringResource(R.string.fear_change_vs_prev) + " · " + FearFormat.day(s.latest.epochDay),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PositionCard(content: MacroDetailContent, semantic: SemanticColors) {
    val s = content.summary
    val id = content.id
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.fear_position_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            content.positions.forEach { row ->
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        when (row.window) {
                            MacroWindow.Y1 -> stringResource(R.string.mkt_window_1y)
                            MacroWindow.Y5 -> stringResource(R.string.mkt_window_5y)
                            MacroWindow.ALL -> stringResource(R.string.mkt_window_all)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MoneyText(
                        stringResource(R.string.fear_window_pct, FearFormat.pct(row.stats.percentile)),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.height(4.dp))
                PercentileTrack(
                    percent = row.stats.percentile,
                    semantic = semantic,
                    reversed = id.role == CompositeRole.LEVEL_INVERTED,
                )
            }
            val note = when (id) {
                MacroIndicatorId.TERM_SPREAD -> stringResource(R.string.mkt_inversion_days, s.invertedDays5y ?: 0)
                MacroIndicatorId.HASH_RATE -> stringResource(R.string.mi_hash_note, FearFormat.pct(s.yoyPct ?: 0.0))
                MacroIndicatorId.SPX_TREND, MacroIndicatorId.BTC_TREND, MacroIndicatorId.HASH_TREND ->
                    stringResource(R.string.mkt_trend_no_score)
                else -> null
            }
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ChartCard(
    content: MacroDetailContent,
    onRange: (MacroRange) -> Unit,
    semantic: SemanticColors,
    market: MarketTokens,
) {
    val id = content.id
    val layerColor = id.layer.layerColor(market)
    val colors = MacroChartColors(
        line = layerColor,
        axisText = MaterialTheme.colorScheme.onSurfaceVariant,
        grid = MaterialTheme.colorScheme.outline,
        reference = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        negativeFill = semantic.fearHigh.copy(alpha = 0.10f),
        crosshair = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        bubbleBg = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
        bubbleText = MaterialTheme.colorScheme.inverseOnSurface,
    )
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 14.dp)) {
            Text(
                stringResource(R.string.fear_chart_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MacroRange.entries.forEach { r ->
                    FilterChip(
                        selected = content.range == r,
                        onClick = { onRange(r) },
                        label = { Text(stringResource(r.labelRes), style = MaterialTheme.typography.labelMedium) },
                    )
                }
            }
            val chart = content.chart
            if (chart == null) {
                Text(
                    stringResource(R.string.fear_chart_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                MacroChart(
                    points = chart,
                    reference = id.reference,
                    decimals = id.decimals,
                    colors = colors,
                    description = stringResource(id.nameRes) + " · " + stringResource(content.range.labelRes),
                    modifier = Modifier.fillMaxWidth().height(240.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                )
                val note = when (id.reference) {
                    ReferenceLine.ZERO -> R.string.mkt_ref_zero
                    ReferenceLine.BASE_100 -> R.string.mkt_ref_base
                    ReferenceLine.ONE -> R.string.mkt_ref_one
                    ReferenceLine.NONE -> null
                }
                if (note != null) {
                    Text(
                        stringResource(note),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ComponentsCard(content: MacroDetailContent, semantic: SemanticColors, market: MarketTokens) {
    val layerColor = content.id.layer.layerColor(market)
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.mkt_components) + " · " + stringResource(content.range.labelRes),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                content.components.forEach { c ->
                    ComponentTile(c, layerColor, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ComponentTile(component: MacroComponent, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Text(
            stringResource(component.labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        MoneyText(
            FearFormat.signedPct(component.changePct),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = color,
        )
        Sparkline(
            values = component.points.map { it.value },
            color = color,
            modifier = Modifier.fillMaxWidth().height(26.dp).padding(top = 4.dp),
        )
    }
}

@Composable
private fun StatsCard(content: MacroDetailContent) {
    val stats = content.rangeStats ?: return
    val id = content.id
    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    stringResource(R.string.mkt_stats_title) + " · " + stringResource(content.range.labelRes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.mkt_stat_count, stats.count),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(stringResource(R.string.mkt_stat_current), macroStatText(content.summary.latest.value, id), Modifier.weight(1f))
                StatTile(stringResource(R.string.fear_stat_max), macroStatText(stats.max, id), Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(stringResource(R.string.fear_stat_min), macroStatText(stats.min, id), Modifier.weight(1f))
                StatTile(stringResource(R.string.fear_stat_mean), macroStatText(stats.mean, id), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MoneyText(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ExplainCard(content: MacroDetailContent) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(
            stringResource(R.string.mkt_explain_title) + " · " + stringResource(content.id.nameRes),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(content.id.explainRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.mkt_disclaimer),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun macroStatText(value: Double, id: MacroIndicatorId): String {
    val unit = id.unitRes?.let { stringResource(it) }.orEmpty()
    val number = if (id in SIGNED_INDICATORS) {
        FearFormat.signed(value, id.decimals)
    } else {
        FearFormat.value(value, id.decimals)
    }
    return when {
        unit.isEmpty() -> number
        unit == "%" -> "$number$unit"
        else -> "$number $unit"
    }
}

@Composable
private fun MacroCenterMessage(text: String, loading: Boolean = false) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (loading) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun MacroEmptyState(onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.fear_empty_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.mkt_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.fear_retry)) }
    }
}

internal fun macroRefreshMessage(context: android.content.Context, result: MacroRefreshResult): String = when (result.outcome) {
    MacroRefreshOutcome.REFRESHED -> context.getString(R.string.mkt_refresh_done)
    MacroRefreshOutcome.SKIPPED -> context.getString(R.string.mkt_refresh_skipped)
    MacroRefreshOutcome.FAILED -> context.getString(R.string.mkt_refresh_failed)
    MacroRefreshOutcome.PARTIAL -> context.getString(R.string.mkt_refresh_partial_count, result.failedCodes.size)
}
