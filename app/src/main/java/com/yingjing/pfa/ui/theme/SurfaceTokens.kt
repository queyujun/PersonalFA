package com.yingjing.pfa.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 全局「暖纸」表面 token（B 方案基底）：页面底色、卡片、描边、阴影、墨色与导航 dock。
 * 与 [BrandColors] 的分工：品牌色负责强调色/渐变，本组负责**材质与层次**，四套主题共用同一套纸感。
 *
 * 浅色 = 暖米纸 + 象牙卡片；深色 = 深炭纸 + 深棕卡片。
 */
data class SurfaceTokens(
    val pageBackground: Color,
    val card: Color,
    val cardBorder: Color,
    val shadow: Color,
    val ink: Color,
    val muted: Color,
    val heroBackground: Color,
    val heroInk: Color,
    val navBackground: Color,
    val navBorder: Color,
    val layerEnv: Color,
    val layerReal: Color,
    val layerSent: Color,
    val layerTrend: Color,
)

val PaperLight = SurfaceTokens(
    pageBackground = Color(0xFFF2ECDF),
    card = Color(0xFFFFFCF4),
    cardBorder = Color(0xFFE6DBC8),
    shadow = Color(0x66503C1E),
    ink = Color(0xFF1E2330),
    muted = Color(0xFF7C7464),
    heroBackground = Color(0xFF1E2330),
    heroInk = Color(0xFFF7F1E4),
    navBackground = Color(0xFFFFFCF4),
    navBorder = Color(0xFFE6DBC8),
    layerEnv = Color(0xFF5B7A61),
    layerReal = Color(0xFFC9942F),
    layerSent = Color(0xFFB84A36),
    layerTrend = Color(0xFF544A78),
)

val PaperDark = SurfaceTokens(
    pageBackground = Color(0xFF14110D),
    card = Color(0xFF211C15),
    cardBorder = Color(0xFF362C20),
    shadow = Color(0x99000000),
    ink = Color(0xFFF3ECDF),
    muted = Color(0xFFA99C88),
    heroBackground = Color(0xFF2A2119),
    heroInk = Color(0xFFF7F1E4),
    navBackground = Color(0xFF211C15),
    navBorder = Color(0xFF362C20),
    layerEnv = Color(0xFF9DBFA0),
    layerReal = Color(0xFFD9A441),
    layerSent = Color(0xFFE08A75),
    layerTrend = Color(0xFFB4A9E4),
)

fun surfaceTokensFor(darkTheme: Boolean): SurfaceTokens = if (darkTheme) PaperDark else PaperLight

val LocalSurfaceTokens = staticCompositionLocalOf { PaperLight }
