package com.yingjing.pfa.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 「极光」市场页 token（A 方案）：深/浅两套极光渐变、玻璃卡片、层色。
 * 只用于市场状态、宏观详情、恐慌指数等行情页；全局其余页面使用 [SurfaceTokens] 暖纸。
 */
data class MarketTokens(
    val gradient: List<Color>,
    val card: Color,
    val cardBorder: Color,
    val shadow: Color,
    val ink: Color,
    val muted: Color,
    val heroGradient: List<Color>,
    val env: Color,
    val real: Color,
    val sent: Color,
    val trend: Color,
)

val AuroraDark = MarketTokens(
    gradient = listOf(Color(0xFF080C16), Color(0xFF0C1222), Color(0xFF0B1A20)),
    card = Color(0x14FFFFFF),
    cardBorder = Color(0x1FFFFFFF),
    shadow = Color(0xCC000000),
    ink = Color(0xFFE9EFFF),
    muted = Color(0xFF93A0BD),
    heroGradient = listOf(Color(0xFF1F8E86), Color(0xFF3E5CC8), Color(0xFF7A4BD6)),
    env = Color(0xFF7DF3DE),
    real = Color(0xFFFBBF24),
    sent = Color(0xFFFB7185),
    trend = Color(0xFFA78BFA),
)

val AuroraLight = MarketTokens(
    gradient = listOf(Color(0xFFEEF2FF), Color(0xFFF6F0FF), Color(0xFFEAF7F4)),
    card = Color(0xCCFFFFFF),
    cardBorder = Color(0x1A33406B),
    shadow = Color(0x3326324F),
    ink = Color(0xFF1B2340),
    muted = Color(0xFF66708C),
    heroGradient = listOf(Color(0xFF177F78), Color(0xFF3452B8), Color(0xFF6A45C4)),
    env = Color(0xFF0E8F86),
    real = Color(0xFFB7791F),
    sent = Color(0xFFC0503C),
    trend = Color(0xFF6D5BD0),
)

fun marketTokensFor(darkTheme: Boolean): MarketTokens = if (darkTheme) AuroraDark else AuroraLight

val LocalMarketTokens = staticCompositionLocalOf { AuroraDark }

/** 市场页嵌套使用的 ColorScheme：深色极光 / 浅色极光。 */
fun marketColorSchemeFor(darkTheme: Boolean): ColorScheme = if (darkTheme) {
    darkColorScheme(
        primary = Color(0xFF7DF3DE),
        onPrimary = Color(0xFF062A28),
        secondary = Color(0xFFA78BFA),
        background = Color(0xFF080C16),
        onBackground = Color(0xFFE9EFFF),
        surface = Color(0xFF0F1526),
        onSurface = Color(0xFFE9EFFF),
        surfaceVariant = Color(0xFF1A2338),
        onSurfaceVariant = Color(0xFFAEB9D6),
        outline = Color(0xFF2A3550),
        outlineVariant = Color(0xFF1B2438),
        error = Color(0xFFFB7185),
        onError = Color(0xFF2A060B),
    )
} else {
    lightColorScheme(
        primary = Color(0xFF0E8F86),
        onPrimary = Color.White,
        secondary = Color(0xFF6D5BD0),
        background = Color(0xFFEEF2FF),
        onBackground = Color(0xFF1B2340),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF1B2340),
        surfaceVariant = Color(0xFFE8ECF8),
        onSurfaceVariant = Color(0xFF66708C),
        outline = Color(0xFFD8DCEA),
        outlineVariant = Color(0xFFE9EDF8),
        error = Color(0xFFC0503C),
        onError = Color.White,
    )
}
