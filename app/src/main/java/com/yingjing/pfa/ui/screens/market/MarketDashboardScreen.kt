package com.yingjing.pfa.ui.screens.market

import androidx.compose.foundation.background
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import kotlin.math.roundToInt
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.FearIndexId
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MarketLayer
import com.yingjing.pfa.domain.usecase.FearIndexStats
import com.yingjing.pfa.domain.usecase.MacroStats
import com.yingjing.pfa.ui.components.GlassCard
import com.yingjing.pfa.ui.components.MoneyText
import com.yingjing.pfa.ui.screens.sentiment.FearFormat
import com.yingjing.pfa.ui.screens.sentiment.LevelPill
import com.yingjing.pfa.ui.screens.sentiment.compositeLabelRes
import com.yingjing.pfa.ui.theme.LocalMarketTokens
import com.yingjing.pfa.ui.theme.MarketBackground
import com.yingjing.pfa.ui.theme.MarketTheme

private val MarketDashboardUi.isEmpty: Boolean
    get() = environment.isEmpty() && real.isEmpty() && sentiment.isEmpty() && trend.isEmpty()

/** 市场状态四层仪表盘：环境 / 实体 / 情绪 / 趋势。 */
@Composable
fun MarketDashboardScreen(
    onBack: () -> Unit,
    onOpenMacro: (MacroIndicatorId) -> Unit,
    onOpenFearDetail: (FearIndexId) -> Unit,
    onOpenFearIndex: () -> Unit,
    viewModel: MarketDashboardViewModel = hiltViewModel(),
) {
    MarketTheme {
        MarketDashboardContent(onBack, onOpenMacro, onOpenFearDetail, onOpenFearIndex, viewModel)
    }
}

@Composable
private fun MarketDashboardContent(
    onBack: () -> Unit,
    onOpenMacro: (MacroIndicatorId) -> Unit,
    onOpenFearDetail: (FearIndexId) -> Unit,
    onOpenFearIndex: () -> Unit,
    viewModel: MarketDashboardViewModel,
) {
    val state by viewModel.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(Unit) { viewModel.refreshIfStale() }
    LaunchedEffect(viewModel) {
        viewModel.refreshEvents.collect { snackbar.showSnackbar(marketRefreshMessage(context, it)) }
    }

    MarketBackground {
        Column(Modifier.fillMaxSize()) {
            MarketTopBar(
                title = stringResource(R.string.mkt_title),
                refreshing = state.refreshing,
                onBack = onBack,
                onRefresh = viewModel::refreshNow,
            )
            if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            when {
                !state.loaded || (state.isEmpty && state.refreshing) ->
                    MarketCenterMessage(stringResource(R.string.mkt_loading_first), loading = true)
                state.isEmpty -> MarketEmptyState(onRetry = viewModel::refreshNow)
                else -> MarketContent(state, onOpenMacro, onOpenFearDetail, onOpenFearIndex)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun MarketContent(
    state: MarketDashboardUi,
    onOpenMacro: (MacroIndicatorId) -> Unit,
    onOpenFearDetail: (FearIndexId) -> Unit,
    onOpenFearIndex: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(R.string.mkt_header_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.asOfDay?.let {
                Text(
                    stringResource(R.string.fear_updated_at, FearFormat.day(it)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        MarketHero(state)

        SectionHeader(MarketLayer.ENVIRONMENT)
        state.environment.forEach { s ->
            MacroCard(s) { onOpenMacro(s.id) }
            Spacer(Modifier.height(9.dp))
        }

        SectionHeader(MarketLayer.REAL)
        state.real.forEach { s ->
            MacroCard(s) { onOpenMacro(s.id) }
            Spacer(Modifier.height(9.dp))
        }

        SectionHeader(MarketLayer.SENTIMENT)
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                state.sentiment.forEach { f -> SentimentRow(f) { onOpenFearDetail(f.id) } }
                state.vixTerm?.let { s -> VixTermRow(s) { onOpenMacro(s.id) } }
                TextButton(onClick = onOpenFearIndex, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.fear_entry_more))
                }
            }
        }

        SectionHeader(MarketLayer.TREND)
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                state.trend.forEach { s -> TrendRow(s) { onOpenMacro(s.id) } }
                Text(
                    stringResource(R.string.mkt_trend_no_score),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        Text(
            stringResource(R.string.mkt_source_footer),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp, bottom = 24.dp),
        )
    }
}

/** 四层温度 hero：2×2 磁贴。 */
@Composable
private fun MarketHero(state: MarketDashboardUi) {
    val market = LocalMarketTokens.current
    val sentimentLevel = state.sentimentScore?.let { FearIndexStats.levelForComposite(it) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.linearGradient(market.heroGradient), RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mkt_title), color = Color.White.copy(alpha = 0.92f), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.mkt_indicator_total, MacroIndicatorId.entries.size + FearIndexId.entries.size),
                color = Color.White.copy(alpha = 0.75f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HeroTile(
                label = stringResource(R.string.mkt_layer_env_short),
                stateText = state.envScore?.let { stringResource(MacroStats.environmentStateRes(it.score)) },
                value = state.envScore?.score,
                hint = stringResource(R.string.mkt_layer_env_hint),
                modifier = Modifier.weight(1f),
            )
            HeroTile(
                label = stringResource(R.string.mkt_layer_real_short),
                stateText = state.realScore?.let { stringResource(MacroStats.realStateRes(it.score)) },
                value = state.realScore?.score,
                hint = stringResource(R.string.mkt_layer_real_hint),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HeroTile(
                label = stringResource(R.string.mkt_layer_sent_short),
                stateText = sentimentLevel?.let { stringResource(it.compositeLabelRes()) },
                value = state.sentimentScore,
                hint = stringResource(R.string.mkt_layer_sent_hint),
                modifier = Modifier.weight(1f),
            )
            HeroTile(
                label = stringResource(R.string.mkt_layer_trend_short),
                stateText = if (state.trend.isEmpty()) null else stringResource(MacroStats.trendStateRes(state.trendAbove, state.trendTotal)),
                value = null,
                valueText = if (state.trend.isEmpty()) "—" else "${state.trendAbove}/${state.trendTotal}",
                hint = stringResource(R.string.mkt_layer_trend_hint),
                showOutOf100 = false,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HeroTile(
    label: String,
    stateText: String?,
    value: Double?,
    hint: String,
    modifier: Modifier = Modifier,
    valueText: String? = null,
    showOutOf100: Boolean = true,
) {
    Column(
        modifier
            .background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelSmall)
            if (stateText != null) LevelPill(stateText, Color.White, onDark = true)
        }
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            MoneyText(
                valueText ?: value?.roundToInt()?.toString() ?: "—",
                color = Color.White,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Black,
            )
            if (showOutOf100) {
                Text("/100", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(bottom = 3.dp))
            }
        }
        Text(hint, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun MarketCenterMessage(text: String, loading: Boolean = false) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (loading) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun MarketEmptyState(onRetry: () -> Unit) {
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

/** 刷新结果 → Snackbar 文案。 */
internal fun marketRefreshMessage(context: android.content.Context, result: MarketRefreshResult): String = when (result.outcome) {
    MarketRefreshOutcome.REFRESHED -> context.getString(R.string.mkt_refresh_done)
    MarketRefreshOutcome.SKIPPED -> context.getString(R.string.mkt_refresh_skipped)
    MarketRefreshOutcome.FAILED -> context.getString(R.string.mkt_refresh_failed)
    MarketRefreshOutcome.PARTIAL -> context.getString(R.string.mkt_refresh_partial_count, result.failedCodes.size)
}
