package com.yingjing.pfa.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import com.yingjing.pfa.ui.theme.LocalMarketTokens
import com.yingjing.pfa.ui.theme.LocalSurfaceTokens

/**
 * 暖纸卡片（B 方案）：象牙底 + 1px 暖线 + 双层柔和阴影，模拟「纸叠纸」的悬浮感。
 * 全局页面（总览、资产、订阅等）使用；市场/恐慌页使用 [GlassCard]。
 */
@Composable
fun PaperCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalSurfaceTokens.current
    val shape = RoundedCornerShape(19.dp)
    val base = modifier
        .shadow(
            elevation = 10.dp,
            shape = shape,
            clip = false,
            ambientColor = tokens.shadow,
            spotColor = tokens.shadow,
        )
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    Card(
        modifier = base,
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = tokens.card),
        border = BorderStroke(1.dp, tokens.cardBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        content = content,
    )
}

/**
 * 极光玻璃卡片（A 方案）：半透明底 + 1px 高光描边 + 大范围软阴影。
 * 仅用于市场状态、宏观详情、恐慌指数等行情页；不要用真实 blur（性能），用半透明+渐变模拟。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalMarketTokens.current
    val shape = RoundedCornerShape(24.dp)
    Card(
        modifier = modifier.shadow(
            elevation = 18.dp,
            shape = shape,
            clip = false,
            ambientColor = tokens.shadow,
            spotColor = tokens.shadow,
        ),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = tokens.card),
        border = BorderStroke(1.dp, tokens.cardBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        content = content,
    )
}
