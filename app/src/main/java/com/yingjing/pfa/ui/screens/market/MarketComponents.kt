package com.yingjing.pfa.ui.screens.market

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.CompositeRole
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MarketLayer
import com.yingjing.pfa.domain.usecase.FearSummary
import com.yingjing.pfa.domain.usecase.MacroLevel
import com.yingjing.pfa.domain.usecase.MacroStats
import com.yingjing.pfa.domain.usecase.MacroSummary
import com.yingjing.pfa.ui.screens.sentiment.ChangeText
import com.yingjing.pfa.ui.screens.sentiment.FearFormat
import com.yingjing.pfa.ui.components.GlassCard
import com.yingjing.pfa.ui.screens.sentiment.LevelPill
import com.yingjing.pfa.ui.screens.sentiment.PercentileTrack
import com.yingjing.pfa.ui.screens.sentiment.Sparkline
import com.yingjing.pfa.ui.screens.sentiment.color
import com.yingjing.pfa.ui.theme.BrandColors
import com.yingjing.pfa.ui.theme.LocalMarketTokens
import com.yingjing.pfa.ui.theme.MarketTokens
import com.yingjing.pfa.ui.theme.SemanticColors
import com.yingjing.pfa.ui.components.MoneyText

/** 四层语义色（极光页）：环境=青绿、实体=琥珀、情绪=珊瑚、趋势=紫。 */
internal fun MarketLayer.layerColor(tokens: MarketTokens): Color = when (this) {
    MarketLayer.ENVIRONMENT -> tokens.env
    MarketLayer.REAL -> tokens.real
    MarketLayer.SENTIMENT -> tokens.sent
    MarketLayer.TREND -> tokens.trend
}

internal fun MacroLevel.levelColor(semantic: SemanticColors): Color = when (this) {
    MacroLevel.VERY_LOW -> semantic.fearVeryLow
    MacroLevel.LOW -> semantic.fearLow
    MacroLevel.NEUTRAL -> semantic.fearNeutral
    MacroLevel.HIGH -> semantic.fearHigh
    MacroLevel.VERY_HIGH -> semantic.fearVeryHigh
}

internal val SIGNED_INDICATORS = setOf(
    MacroIndicatorId.TERM_SPREAD,
    MacroIndicatorId.CREDIT_SPREAD,
    MacroIndicatorId.FIN_CONDITIONS,
    MacroIndicatorId.SPX_TREND,
    MacroIndicatorId.BTC_TREND,
    MacroIndicatorId.HASH_TREND,
)

/** 指标主值文本（含单位；差值型带正负号）。 */
@Composable
internal fun macroValueText(s: MacroSummary): String {
    val unit = s.id.unitRes?.let { stringResource(it) }.orEmpty()
    val number = if (s.id in SIGNED_INDICATORS) {
        FearFormat.signed(s.latest.value, s.id.decimals)
    } else {
        FearFormat.value(s.latest.value, s.id.decimals)
    }
    return when {
        unit.isEmpty() -> number
        unit == "%" -> "$number$unit"
        else -> "$number $unit"
    }
}

@Composable
internal fun macroStateText(s: MacroSummary): String? = when (s.id.layer) {
    MarketLayer.ENVIRONMENT -> stringResource(MacroStats.environmentStateRes(s.positionPct))
    MarketLayer.REAL -> stringResource(MacroStats.realStateRes(s.positionPct))
    MarketLayer.TREND -> stringResource(
        MacroStats.trendStateRes(if (s.latest.value > 0) 1 else 0, 1),
    )
    MarketLayer.SENTIMENT -> null
}

@Composable
internal fun macroStateColor(s: MacroSummary, semantic: SemanticColors, tokens: MarketTokens): Color =
    if (s.id.layer == MarketLayer.TREND) {
        s.id.layer.layerColor(tokens)
    } else {
        MacroStats.levelFor(s.positionPct).levelColor(semantic)
    }

@Composable
internal fun MacroCard(s: MacroSummary, onClick: () -> Unit) {
    val semantic = com.yingjing.pfa.ui.theme.LocalSemanticColors.current
    val market = LocalMarketTokens.current
    val color = s.id.layer.layerColor(market)
    val name = stringResource(s.id.nameRes)
    val state = macroStateText(s)
    val isHash = s.id == MacroIndicatorId.HASH_RATE
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.cd_mkt_open, name)) { onClick() },
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(s.id.subtitleRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    MoneyText(
                        macroValueText(s),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    if (isHash) {
                        Text(
                            stringResource(R.string.mkt_yoy, FearFormat.signedPct(s.yoy ?: 0.0)),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        ChangeText(s.change, s.changePct, s.id.decimals)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (isHash) {
                        stringResource(R.string.mkt_pct_yoy_5y, FearFormat.pct(s.trackPct))
                    } else {
                        stringResource(R.string.mkt_pct_5y, FearFormat.pct(s.trackPct))
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state != null) {
                    LevelPill(state, macroStateColor(s, semantic, market))
                }
            }
            Spacer(Modifier.height(5.dp))
            PercentileTrack(
                percent = s.trackPct,
                semantic = semantic,
                reversed = s.id.role == CompositeRole.LEVEL_INVERTED,
            )
            Sparkline(
                values = s.spark,
                color = color,
                modifier = Modifier.fillMaxWidth().height(34.dp).padding(top = 7.dp),
            )
            val note = when (s.id) {
                MacroIndicatorId.TERM_SPREAD -> stringResource(R.string.mkt_inversion_days, s.invertedDays5y ?: 0)
                MacroIndicatorId.HASH_RATE -> stringResource(R.string.mi_hash_note, FearFormat.pct(s.yoyPct ?: 0.0))
                MacroIndicatorId.COPPER_GOLD, MacroIndicatorId.FOOD_BASKET ->
                    stringResource(R.string.mkt_since, s.sinceYear.toString())
                else -> null
            }
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** 情绪层单行：名称 / 当前值 / 近 1 年分位条 / 档位。 */
@Composable
internal fun SentimentRow(f: FearSummary, onClick: () -> Unit) {
    val semantic = com.yingjing.pfa.ui.theme.LocalSemanticColors.current
    val name = stringResource(f.id.nameRes)
    val barPct = if (f.zone != null) f.latest.value.coerceIn(0.0, 100.0) else f.oneYear.percentile
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.cd_mkt_open, name)) { onClick() }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(92.dp))
        Box(
            Modifier
                .weight(1f)
                .height(5.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(99.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth((barPct / 100.0).toFloat())
                    .height(5.dp)
                    .background(f.level.color(semantic), RoundedCornerShape(99.dp)),
            )
        }
        Spacer(Modifier.width(10.dp))
        MoneyText(
            FearFormat.value(f.latest.value, f.id.decimals),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(56.dp),
            textAlign = TextAlign.End,
        )
        Text(
            f.zone?.let { stringResource(it.labelRes) } ?: stringResource(f.level.labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = f.level.color(semantic),
            modifier = Modifier.width(60.dp),
            textAlign = TextAlign.End,
        )
    }
}

/** VIX/VIX3M 期限结构行（情绪层，不计入综合分）。 */
@Composable
internal fun VixTermRow(s: MacroSummary, onClick: () -> Unit) {
    val market = LocalMarketTokens.current
    val name = stringResource(s.id.nameRes)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.cd_mkt_open, name)) { onClick() }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(92.dp))
        Box(
            Modifier
                .weight(1f)
                .height(5.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(99.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth((s.levelPct / 100.0).toFloat())
                    .height(5.dp)
                    .background(market.env, RoundedCornerShape(99.dp)),
            )
        }
        Spacer(Modifier.width(10.dp))
        MoneyText(
            FearFormat.value(s.latest.value, s.id.decimals),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(56.dp),
            textAlign = TextAlign.End,
        )
        Text(
            FearFormat.pct(s.oneYear.percentile),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(60.dp),
            textAlign = TextAlign.End,
        )
    }
}

/** 趋势层单行：名称 / 200 日线偏离（%）/ 位置条 / 位置分位。 */
@Composable
internal fun TrendRow(s: MacroSummary, onClick: () -> Unit) {
    val market = LocalMarketTokens.current
    val name = stringResource(s.id.nameRes)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.cd_mkt_open, name)) { onClick() }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(110.dp))
        Box(
            Modifier
                .weight(1f)
                .height(5.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(99.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth((s.levelPct / 100.0).toFloat())
                    .height(5.dp)
                    .background(market.trend, RoundedCornerShape(99.dp)),
            )
        }
        Spacer(Modifier.width(10.dp))
        MoneyText(
            FearFormat.signed(s.latest.value, s.id.decimals) + "%",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(62.dp),
            textAlign = TextAlign.End,
        )
        Text(
            stringResource(R.string.mkt_position, FearFormat.pct(s.levelPct)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(64.dp),
            textAlign = TextAlign.End,
        )
    }
}

@Composable
internal fun SectionHeader(layer: MarketLayer) {
    val market = LocalMarketTokens.current
    Row(
        Modifier.fillMaxWidth().padding(top = 15.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(layer.layerColor(market), RoundedCornerShape(2.dp)),
        )
        Spacer(Modifier.width(6.dp))
        Text(stringResource(layer.titleRes), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(
            stringResource(layer.hintRes),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun MarketTopBar(title: String, refreshing: Boolean, onBack: () -> Unit, onRefresh: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        IconButton(onClick = onRefresh, enabled = !refreshing) {
            if (refreshing) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.cd_mkt_refresh))
            }
        }
    }
}

/** 四层温度条（入口卡 / hero 共用的横向轨道）。 */
@Composable
internal fun LayerTrack(percent: Double, color: Color) {
    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
        val h = size.height
        drawRoundRect(
            color = color.copy(alpha = 0.16f),
            size = Size(size.width, h),
            cornerRadius = CornerRadius(h / 2f),
        )
        drawRoundRect(
            color = color,
            size = Size(size.width * (percent.coerceIn(0.0, 100.0) / 100.0).toFloat(), h),
            cornerRadius = CornerRadius(h / 2f),
            topLeft = Offset.Zero,
        )
    }
}
