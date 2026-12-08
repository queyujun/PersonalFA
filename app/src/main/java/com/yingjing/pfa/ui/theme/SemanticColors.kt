package com.yingjing.pfa.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 数据语义色（涨跌 / 分类 / 自定义组合）：按深浅模式提供两套取值，
 * 浅色 = [Color.kt] 暖纸「矿物光谱」，深色 = 同色相往亮调的变体（在炭纸背景上保证对比度）。
 *
 * 与 [BrandColors] 同构：由 [PersonalFaTheme] 解析后经 [LocalSemanticColors] 分发，
 * 自绘图表 / 纯函数取色统一从 Local 读取，不直接引用顶层常量（顶层常量保留作浅色值）。
 *
 * 中国市场惯例：红涨 / 绿跌，两套模式均保持该语义。
 */
data class SemanticColors(
    val gain: Color,
    val loss: Color,
    val cat1: Color, // 房产
    val cat2: Color, // 存款
    val cat3: Color, // 股票
    val cat4: Color, // 黄金
    val cat5: Color, // 国债
    val cat6: Color, // 区块链
    val cat7: Color, // 公司股权
    val cat8: Color, // 场外基金
    val cat9: Color, // 其他
    val customCombo: Color,
    // 恐慌程度五档（市场情绪页）：平静绿 → 中性灰 → 恐慌红。与红涨绿跌语义独立。
    val fearVeryLow: Color = FearVeryLow,
    val fearLow: Color = FearLow,
    val fearNeutral: Color = FearNeutral,
    val fearHigh: Color = FearHigh,
    val fearVeryHigh: Color = FearVeryHigh,
    /** 走势图叠加序列（价格）线色：与品牌主色区分的琥珀色。 */
    val overlayLine: Color = OverlayLine,
)

/** 当前语义色；由 [PersonalFaTheme] 按深浅模式解析后提供。默认浅色套 = 既有常量。 */
val LocalSemanticColors = staticCompositionLocalOf {
    SemanticColorsLight
}

/** 浅色套：直接复用 [Color.kt] 顶层常量（暖纸「矿物光谱」）。 */
val SemanticColorsLight = SemanticColors(
    gain = GainRed,
    loss = LossGreen,
    cat1 = Cat1,
    cat2 = Cat2,
    cat3 = Cat3,
    cat4 = Cat4,
    cat5 = Cat5,
    cat6 = Cat6,
    cat7 = Cat7,
    cat8 = Cat8,
    cat9 = Cat9,
    customCombo = CustomCombo,
)

/**
 * 深色套：同色相往亮提，九分类色保持色相错开，走势 / 饼图在炭纸背景上依旧可辨。
 */
val SemanticColorsDark = SemanticColors(
    gain = Color(0xFFEF6E6E),
    loss = Color(0xFF57D867),
    cat1 = Color(0xFF8FB6CE), // 房产 — 矿物蓝提亮
    cat2 = Color(0xFFE3A27D), // 存款 — 陶土提亮
    cat3 = Color(0xFF82A0E0), // 股票 — 靛蓝提亮
    cat4 = Color(0xFFE9C46A), // 黄金 — 赭黄提亮
    cat5 = Color(0xFFD98FA3), // 国债 — 玫瑰提亮
    cat6 = Color(0xFF5FC0B0), // 区块链 — 松石提亮
    cat7 = Color(0xFFC49BD0), // 公司股权 — 紫水晶提亮
    cat8 = Color(0xFFB5C47A), // 场外基金 — 橄榄提亮
    cat9 = Color(0xFFB7BCC5), // 其他 — 石墨提亮
    customCombo = Color(0xFFE07AB8),
    fearVeryLow = Color(0xFF5FD49A),
    fearLow = Color(0xFFA6DE8C),
    fearNeutral = Color(0xFFB4BCC8),
    fearHigh = Color(0xFFFF9A6B),
    fearVeryHigh = Color(0xFFFF6E61),
    overlayLine = Color(0xFFFFC266),
)

/** 按深浅模式解析语义色。 */
fun semanticColorsFor(darkTheme: Boolean): SemanticColors =
    if (darkTheme) SemanticColorsDark else SemanticColorsLight
