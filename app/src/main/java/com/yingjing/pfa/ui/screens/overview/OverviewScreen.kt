package com.yingjing.pfa.ui.screens.overview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.AssetCategory
import com.yingjing.pfa.domain.usecase.PortfolioSummary
import com.yingjing.pfa.ui.components.AssetPieChart
import com.yingjing.pfa.ui.components.MoneyText
import com.yingjing.pfa.ui.components.PaperCard
import com.yingjing.pfa.ui.components.NetWorthTrendChart
import com.yingjing.pfa.ui.components.PieSlice
import com.yingjing.pfa.ui.components.SectionTitle
import com.yingjing.pfa.ui.components.StackedAreaSeries
import com.yingjing.pfa.ui.components.StackedAreaTrendChart
import com.yingjing.pfa.ui.format.MoneyFormat
import com.yingjing.pfa.ui.screens.capex.CapexEntryCard
import com.yingjing.pfa.ui.screens.market.MarketEntryCard
import com.yingjing.pfa.ui.theme.LocalBrandColors
import com.yingjing.pfa.ui.theme.LocalSemanticColors
import com.yingjing.pfa.ui.theme.LocalSurfaceTokens
import com.yingjing.pfa.ui.theme.SemanticColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Psychology

@Composable
fun OverviewScreen(
    onOpenTrend: () -> Unit = {},
    onOpenAiReport: () -> Unit = {},
    onOpenAiInsight: () -> Unit = {},
    onOpenMarket: () -> Unit = {},
    onOpenCapex: () -> Unit = {},
    viewModel: OverviewViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val summary = state.summary
    val categoryNames = AssetCategory.entries.associateWith { stringResource(it.displayRes) }
    // 全局暖纸底色（B 方案）：与卡片、导航 dock 共用同一套 SurfaceTokens。
    val pageBg = LocalSurfaceTokens.current.pageBackground
    val semantic = LocalSemanticColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(pageBg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(stringResource(R.string.overview_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))

        NetWorthCard(summary)

        Spacer(Modifier.height(12.dp))
        TrendCard(state, onOpenTrend)

        // 资产分布紧跟在净值走势之后：两者是同一组「我的资产长什么样」的信息，
        // 放在一起才连贯；原先放在页面底部，要滚过市场/AI 卡才能看到。
        if (summary != null) {
            val slices = summary.byCategory
                .filter { it.category != AssetCategory.LIABILITY && it.amount > 0 }
                .sortedByDescending { it.amount }
                .map { PieSlice(categoryNames[it.category] ?: it.category.name, it.amount, colorFor(it.category, semantic)) }
            if (slices.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                PaperCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        SectionTitle(stringResource(R.string.overview_asset_distribution))
                        Spacer(Modifier.height(10.dp))
                        AssetPieChart(
                            slices = slices,
                            currencySymbol = stringResource(summary.displayCurrency.symbolRes),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 市场情绪入口：综合恐慌温度 + 关键指数，点击进入恐慌指数页（与持仓无关，空持仓也显示）。
        Spacer(Modifier.height(12.dp))
        MarketEntryCard(onOpen = onOpenMarket)

        // AI 资本开支：四层观察独立页；与持仓无关，空持仓也显示。
        Spacer(Modifier.height(12.dp))
        CapexEntryCard(onOpen = onOpenCapex)

        // AI 助手双入口：报告（可导出长文）+ 持仓分析（聚焦问题与建议）。空持仓时禁用。
        // IntrinsicSize.Min + fillMaxHeight：两卡高度取较高者，文案换行也不会高低不齐。
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AiEntryCard(
                title = stringResource(R.string.ai_report_title),
                subtitle = stringResource(R.string.ai_report_entry_subtitle),
                icon = Icons.Outlined.Psychology,
                enabled = state.hasHoldings,
                onClick = onOpenAiReport,
                modifier = Modifier.weight(1f),
            )
            AiEntryCard(
                title = stringResource(R.string.ai_insight_title),
                subtitle = stringResource(R.string.ai_insight_entry_subtitle),
                icon = Icons.Outlined.Insights,
                enabled = state.hasHoldings,
                onClick = onOpenAiInsight,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.overview_price_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NetWorthCard(summary: PortfolioSummary?) {
    val symbol = summary?.displayCurrency?.let { stringResource(it.symbolRes) } ?: ""
    val surface = LocalSurfaceTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(surface.heroBackground),
    ) {
        Column(Modifier.padding(20.dp)) {
            SectionTitle(
                stringResource(R.string.overview_net_worth),
                color = surface.heroInk,
                accent = surface.heroInk.copy(alpha = 0.9f),
            )
            Spacer(Modifier.height(8.dp))
            MoneyText(
                summary?.let { MoneyFormat.format(it.netWorth, symbol) } ?: "—",
                color = surface.heroInk,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Serif,
            )
            if (summary != null) {
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    NetWorthBreakdownRow(
                        label = stringResource(R.string.overview_total_assets),
                        amount = MoneyFormat.formatFixed2(summary.totalAssets, symbol),
                    )
                    NetWorthBreakdownRow(
                        label = stringResource(R.string.overview_total_liabilities),
                        amount = MoneyFormat.formatFixed2(summary.totalLiabilities, symbol),
                    )
                }
            }
        }
    }
}

/**
 * 总资产 / 总负债的一行：左标签 + 右金额。两行共用此布局，金额用等宽字体
 * 且右对齐到同一右边缘，使两个数字的小数位、个位纵向对齐（数字低位对齐）。
 * 标签与数字分置两端，避免数字过大时一行放不下。
 */
@Composable
private fun NetWorthBreakdownRow(
    label: String,
    amount: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = LocalSurfaceTokens.current.heroInk.copy(alpha = 0.72f),
            style = MaterialTheme.typography.bodySmall,
        )
        MoneyText(
            amount,
            modifier = Modifier.padding(start = 12.dp),
            color = LocalSurfaceTokens.current.heroInk.copy(alpha = 0.9f),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun TrendCard(state: OverviewUiState, onOpenTrend: () -> Unit) {
    val trend = state.trend
    val stacked = state.stackedTrend
    val categoryNames = AssetCategory.entries.associateWith { stringResource(it.displayRes) }
    val semantic = LocalSemanticColors.current

    PaperCard(modifier = Modifier.fillMaxWidth(), onClick = onOpenTrend) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionTitle(
                    stringResource(R.string.overview_trend),
                    modifier = Modifier.weight(1f),
                )
                Text(stringResource(R.string.overview_detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(10.dp))
            if (trend.size >= 2) {
                // 堆叠面积图：按资产类别分层着色，顶部包络线=总资产走势。
                val series = stacked.series
                    .filter { it.values.any { v -> v > 0.0 } }
                    .map { s ->
                        StackedAreaSeries(
                            name = categoryNames[s.category] ?: s.category.name,
                            color = colorFor(s.category, semantic),
                            values = s.values,
                        )
                    }
                if (series.isNotEmpty()) {
                    StackedAreaTrendChart(
                        series = series,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                    )
                } else {
                    // 分类快照尚未积累，退回单线总净值。
                    NetWorthTrendChart(
                        points = trend,
                        lineColor = LocalBrandColors.current.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                    )
                }
            } else {
                Text(
                    stringResource(R.string.trend_accumulating_short),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * AI 功能入口卡：左图标 + 标题/副标题，样式对齐 TrendCard（同圆角 Card + 16dp 内边距）。
 * [enabled] 为 false 时整卡置灰不可点（空持仓场景）。
 */
@Composable
private fun AiEntryCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PaperCard(
        modifier = modifier.fillMaxHeight(),
        onClick = if (enabled) onClick else null,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                )
                Text(
                    if (enabled) subtitle else stringResource(R.string.ai_empty_holdings_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun colorFor(category: AssetCategory, semantic: SemanticColors): Color = when (category) {
    AssetCategory.REAL_ESTATE -> semantic.cat1
    AssetCategory.DEPOSIT -> semantic.cat2
    AssetCategory.STOCK -> semantic.cat3
    AssetCategory.GOLD -> semantic.cat4
    AssetCategory.BOND -> semantic.cat5
    AssetCategory.CRYPTO -> semantic.cat6
    AssetCategory.EQUITY -> semantic.cat7
    AssetCategory.OTC_FUND -> semantic.cat8
    AssetCategory.MISC -> semantic.cat9
    AssetCategory.LIABILITY -> semantic.cat2
}
