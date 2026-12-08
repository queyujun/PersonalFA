package com.yingjing.pfa.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * 数据语义色浅色常量：涨跌 / 分类 / 自定义组合（跨主题保持一致，确保辨识度不随主题变化）。
 *
 * 中国市场惯例：红涨 / 绿跌，颜色固定以保证语义辨识。
 * 资产分类色为固定顺序（房产/存款/股票/黄金/国债/区块链/公司股权/场外基金/其他），
 * 走势/饼图依赖该稳定色序区分类别。
 *
 * 分类色采用「矿物光谱」：中低饱和、明度有台阶，贴暖纸底；股票用靛蓝而非绿色，
 * 避免与「绿跌」语义混淆。深色模式取 [SemanticColors]（同色相提亮变体）；
 * UI 取色应经 [LocalSemanticColors]，不直接引用这些常量（[BrandColors.kt] 与
 * [AvatarCircle] 为既有浅色/确定性用法，保持引用）。
 */
val GainRed = Color(0xFFD03B3B)
val LossGreen = Color(0xFF0CA30C)

// 资产分类色（固定顺序：房产/存款/股票/黄金/国债/区块链/公司股权/场外基金/其他）
// 暖纸「矿物光谱」：中低饱和、色相错开、明度有台阶。
val Cat1 = Color(0xFF3F6F8C)  // 房产 — 矿物蓝
val Cat2 = Color(0xFFA9653F)  // 存款 — 陶土
val Cat3 = Color(0xFF3E4E8F)  // 股票 — 靛蓝（不用绿，避免与绿跌混淆）
val Cat4 = Color(0xFFA87A1E)  // 黄金 — 赭黄
val Cat5 = Color(0xFFA34F66)  // 国债 — 玫瑰
val Cat6 = Color(0xFF237A6D)  // 区块链 — 松石
val Cat7 = Color(0xFF8A5A86)  // 公司股权 — 紫水晶
val Cat8 = Color(0xFF55682A)  // 场外基金 — 深橄榄
val Cat9 = Color(0xFF6F747D)  // 其他 — 石墨

// 自定义组合走势线（用户多选资产类别合计），洋红，区别于上述固定分类色
val CustomCombo = Color(0xFFC2559B)

// 恐慌程度五档（浅色）：平静绿 → 偏低黄绿 → 中性灰 → 偏高橙 → 极高红
val FearVeryLow = Color(0xFF2F9E6F)
val FearLow = Color(0xFF7FB35A)
val FearNeutral = Color(0xFF8E959F)
val FearHigh = Color(0xFFE0782F)
val FearVeryHigh = Color(0xFFCF3B30)

// 恐慌指数走势叠加价格线（琥珀）
val OverlayLine = Color(0xFFD08A1E)
