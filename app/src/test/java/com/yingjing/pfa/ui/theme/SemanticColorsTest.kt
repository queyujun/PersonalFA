package com.yingjing.pfa.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SemanticColorsTest {

    @Test
    fun semanticColorsForDistinguishesDarkAndLight() {
        val light = semanticColorsFor(darkTheme = false)
        val dark = semanticColorsFor(darkTheme = true)
        // 深浅模式应给出两套不同语义色
        assertNotEquals(light, dark)
        assertNotEquals(light.gain, dark.gain)
        assertNotEquals(light.loss, dark.loss)
        assertNotEquals(light.cat1, dark.cat1)
        assertNotEquals(light.cat9, dark.cat9)
        assertNotEquals(light.customCombo, dark.customCombo)
    }

    @Test
    fun semanticColorsLightMatchesColorConstants() {
        // 浅色套 = Color.kt 暖纸「矿物光谱」常量
        val light = semanticColorsFor(darkTheme = false)
        assertEquals(GainRed, light.gain)
        assertEquals(LossGreen, light.loss)
        assertEquals(Cat1, light.cat1)
        assertEquals(Cat2, light.cat2)
        assertEquals(Cat3, light.cat3)
        assertEquals(Cat4, light.cat4)
        assertEquals(Cat5, light.cat5)
        assertEquals(Cat6, light.cat6)
        assertEquals(Cat7, light.cat7)
        assertEquals(Cat8, light.cat8)
        assertEquals(Cat9, light.cat9)
        assertEquals(CustomCombo, light.customCombo)
    }

    @Test
    fun semanticColorsDarkIsBrighterThanLight() {
        // 深色套为提亮变体：每个深色值的亮度（HSL l 分量）应高于对应浅色值
        val light = semanticColorsFor(darkTheme = false)
        val dark = semanticColorsFor(darkTheme = true)
        val pairs = listOf(
            light.gain to dark.gain,
            light.loss to dark.loss,
            light.cat1 to dark.cat1,
            light.cat2 to dark.cat2,
            light.cat3 to dark.cat3,
            light.cat4 to dark.cat4,
            light.cat5 to dark.cat5,
            light.cat6 to dark.cat6,
            light.cat7 to dark.cat7,
            light.cat8 to dark.cat8,
            light.cat9 to dark.cat9,
            light.customCombo to dark.customCombo,
        )
        pairs.forEach { (l, d) -> assert(hslLightness(d) > hslLightness(l)) { "dark $d should be brighter than light $l" } }
    }

    @Test
    fun categoryColorsKeepChartContrastOnPaper() {
        // 9 类资产 + 自定义组合都是图表填充/线色，按 WCAG 非文本图形下限 3:1 校验。
        // 浅色取比卡片更深的页面底、深色取比页面更亮的卡片底，用各自更严的背景。
        val light = semanticColorsFor(darkTheme = false)
        val lightColors = listOf(
            light.cat1, light.cat2, light.cat3, light.cat4, light.cat5,
            light.cat6, light.cat7, light.cat8, light.cat9, light.customCombo,
        )
        lightColors.forEach { color ->
            val ratio = contrastRatio(color, PaperLight.pageBackground)
            assert(ratio >= 3f) { "light $color contrast $ratio is below 3:1 on PaperLight" }
        }
        val dark = semanticColorsFor(darkTheme = true)
        val darkColors = listOf(
            dark.cat1, dark.cat2, dark.cat3, dark.cat4, dark.cat5,
            dark.cat6, dark.cat7, dark.cat8, dark.cat9, dark.customCombo,
        )
        darkColors.forEach { color ->
            val ratio = contrastRatio(color, PaperDark.card)
            assert(ratio >= 3f) { "dark $color contrast $ratio is below 3:1 on PaperDark card" }
        }
    }

    @Test
    fun semanticColorsDarkKeepsHueOrderDistinct() {
        // 深色套九分类色两两不同（饼图/走势图依赖色序区分）
        val dark = semanticColorsFor(darkTheme = true)
        val cats = listOf(dark.cat1, dark.cat2, dark.cat3, dark.cat4, dark.cat5, dark.cat6, dark.cat7, dark.cat8, dark.cat9)
        assertEquals(cats.size, cats.toSet().size)
    }

    /** 近似 HSL 亮度 l = (max(r,g,b) + min(r,g,b)) / 2，足够比较明暗。 */
    private fun hslLightness(c: Color): Float {
        val r = c.red
        val g = c.green
        val b = c.blue
        return (maxOf(r, g, b) + minOf(r, g, b)) / 2f
    }

    /** WCAG 相对对比度（Color.luminance 为线性 sRGB 相对亮度）。 */
    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }
}
