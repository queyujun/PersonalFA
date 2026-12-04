package com.yingjing.pfa.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush

/**
 * 市场/恐慌页的嵌套主题（A 方案）：在全局暖纸主题之上，提供极光深色或极光浅色的
 * ColorScheme 与内容色，使页面内既有的 `MaterialTheme.colorScheme.*` 自动适配。
 * 不改变全局主题选择；离开这些页面即恢复暖纸。
 */
@Composable
fun MarketTheme(content: @Composable () -> Unit) {
    val dark = LocalDarkTheme.current
    val scheme = marketColorSchemeFor(dark)
    MaterialTheme(colorScheme = scheme, typography = Typography) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground) {
            content()
        }
    }
}

/** 极光页面底：三段线性渐变，替代纯色 pageBackground。 */
@Composable
fun MarketBackground(content: @Composable BoxScope.() -> Unit) {
    val tokens = LocalMarketTokens.current
    Box(
        Modifier.fillMaxSize().background(Brush.linearGradient(tokens.gradient)),
        content = content,
    )
}
