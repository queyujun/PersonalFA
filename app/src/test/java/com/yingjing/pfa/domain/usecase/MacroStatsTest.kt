package com.yingjing.pfa.domain.usecase

import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.FearIndexId
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MacroRawSeries
import com.yingjing.pfa.domain.model.MarketLayer
import com.yingjing.pfa.domain.model.PriceSeriesId
import com.yingjing.pfa.domain.model.SeriesPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class MacroStatsTest {

    private fun series(n: Int, start: Long = 10_000, f: (Int) -> Double): List<SeriesPoint> =
        (0 until n).map { SeriesPoint(start + it, f(it)) }

    @Test
    fun `percentile uses midrank`() {
        assertEquals(50.0, MacroStats.percentileOf(listOf(5.0, 5.0, 5.0, 5.0), 5.0), 1e-9)
        assertEquals(87.5, MacroStats.percentileOf(listOf(1.0, 2.0, 3.0, 4.0), 4.0), 1e-9)
        assertEquals(12.5, MacroStats.percentileOf(listOf(1.0, 2.0, 3.0, 4.0), 1.0), 1e-9)
        assertEquals(50.0, MacroStats.percentileOf(emptyList(), 3.0), 1e-9)
    }

    @Test
    fun `ratio aligns by day and skips zero denominators`() {
        val a = listOf(SeriesPoint(1, 10.0), SeriesPoint(2, 20.0), SeriesPoint(3, 30.0))
        val b = listOf(SeriesPoint(1, 5.0), SeriesPoint(2, 0.0), SeriesPoint(3, 15.0))
        assertEquals(
            listOf(SeriesPoint(1, 2.0), SeriesPoint(3, 2.0)),
            MacroDerived.ratio(a, b),
        )
        assertTrue(MacroDerived.ratio(a, emptyList()).isEmpty())
    }

    @Test
    fun `basket compounds equal-weighted log returns`() {
        // 三个品种同涨 10% → 篮子 100 → 110
        val a = listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 110.0))
        val b = listOf(SeriesPoint(1, 200.0), SeriesPoint(2, 220.0))
        val c = listOf(SeriesPoint(1, 50.0), SeriesPoint(2, 55.0))
        val basket = MacroDerived.basket(listOf(a, b, c))
        assertEquals(2, basket.size)
        assertEquals(100.0, basket[0].value, 1e-9)
        assertEquals(110.0, basket[1].value, 1e-6)
    }

    @Test
    fun `basket averages heterogeneous returns`() {
        val a = listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 110.0)) // +10%
        val b = listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 100.0)) // 0
        val c = listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 90.0))  // -10%
        val expected = 100 * exp((ln(1.1) + 0.0 + ln(0.9)) / 3)
        assertEquals(expected, MacroDerived.basket(listOf(a, b, c)).last().value, 1e-6)
    }

    @Test
    fun `basket uses common days only`() {
        val a = listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 110.0), SeriesPoint(3, 120.0))
        val b = listOf(SeriesPoint(2, 50.0), SeriesPoint(3, 55.0))
        val basket = MacroDerived.basket(listOf(a, b))
        assertEquals(listOf(2L, 3L), basket.map { it.epochDay })
        assertEquals(100.0, basket.first().value, 1e-9)
    }

    @Test
    fun `deviation200 omits first 199 points and computes percent`() {
        val flat = series(200) { 10.0 }
        val dev = MacroDerived.deviation200(flat)
        assertEquals(1, dev.size)
        assertEquals(0.0, dev.single().value, 1e-9)

        val spiked = series(201) { if (it == 200) 20.0 else 10.0 }
        val spikeDev = MacroDerived.deviation200(spiked)
        assertEquals(2, spikeDev.size)
        val mean = (199 * 10.0 + 20.0) / 200
        assertEquals((20.0 / mean - 1) * 100, spikeDev.last().value, 1e-9)

        assertTrue(MacroDerived.deviation200(series(199) { 1.0 }).isEmpty())
    }

    @Test
    fun `yoy requires exactly one year of history`() {
        val s = listOf(SeriesPoint(0, 100.0), SeriesPoint(1, 100.0), SeriesPoint(365, 110.0), SeriesPoint(366, 121.0))
        val yoy = MacroDerived.yoy(s)
        assertEquals(listOf(365L, 366L), yoy.map { it.epochDay })
        assertEquals(10.0, yoy[0].value, 1e-9)
        assertEquals(21.0, yoy[1].value, 1e-9)
        // 0 为基期时跳过
        assertTrue(MacroDerived.yoy(listOf(SeriesPoint(0, 0.0), SeriesPoint(365, 1.0))).isEmpty())
    }

    @Test
    fun `normalize rebases to 100 and rejects non-positive base`() {
        assertEquals(
            listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 150.0)),
            MacroDerived.normalize(listOf(SeriesPoint(1, 50.0), SeriesPoint(2, 75.0))),
        )
        assertTrue(MacroDerived.normalize(listOf(SeriesPoint(1, 0.0), SeriesPoint(2, 1.0))).isEmpty())
        assertTrue(MacroDerived.normalize(emptyList()).isEmpty())
    }

    @Test
    fun `term spread is inverted for composite but track uses level`() {
        val s = series(800) { i -> 0.001 + 2.0 * i / 799.0 } // 正数 → 2
        val summary = MacroStats.summarize(MacroIndicatorId.TERM_SPREAD, s)!!
        assertEquals(summary.levelPct, 100.0 - summary.positionPct, 1e-9)
        assertEquals(summary.levelPct, summary.trackPct, 1e-9)
        assertTrue(summary.levelPct > 99.0)
        assertEquals(0, summary.invertedDays5y)
    }

    @Test
    fun `term spread counts inverted days`() {
        val s = series(400) { i -> if (i < 100 || i in 200..299) -0.5 else 0.5 }
        val summary = MacroStats.summarize(MacroIndicatorId.TERM_SPREAD, s)!!
        assertEquals(200, summary.invertedDays5y)
    }

    @Test
    fun `hash rate uses yoy percentile as position`() {
        val s = series(900) { 100.0 + it } // 单边上涨
        val summary = MacroStats.summarize(MacroIndicatorId.HASH_RATE, s)!!
        assertNotNull(summary.yoy)
        assertNotNull(summary.yoyPct)
        assertEquals(summary.yoyPct!!, summary.positionPct, 1e-9)
        assertEquals(summary.yoyPct!!, summary.trackPct, 1e-9)
    }

    @Test
    fun `hash series converts TH per second to EH per second`() {
        val raw = mapOf(MacroRawSeries.HASH_RATE.code to listOf(SeriesPoint(1, 1_053_011_899.0)))
        val converted = MacroStats.seriesFor(MacroIndicatorId.HASH_RATE, raw)
        assertEquals(1_053.011899, converted.single().value, 1e-6)
    }

    @Test
    fun `vix term uses vix over vix3m`() {
        val raw = mapOf(
            FearIndexId.VIX.code to listOf(SeriesPoint(1, 18.0)),
            MacroRawSeries.VIX3M.code to listOf(SeriesPoint(1, 20.0)),
        )
        assertEquals(0.9, MacroStats.seriesFor(MacroIndicatorId.VIX_TERM, raw).single().value, 1e-9)
    }

    @Test
    fun `layer score averages only composite roles`() {
        val raw = mapOf(
            MacroRawSeries.T10Y2Y.code to series(800) { i -> 0.0 + i * 0.001 },
            MacroRawSeries.BAA_SPREAD.code to series(800) { 1.5 },
            MacroRawSeries.NFCI.code to series(800) { -0.4 },
            MacroRawSeries.COPPER.code to series(800) { 120.0 },
            MacroRawSeries.GOLD.code to series(800) { 120.0 },
            MacroRawSeries.SOYBEAN.code to series(800) { 1200.0 },
            MacroRawSeries.CORN.code to series(800) { 500.0 },
            MacroRawSeries.WHEAT.code to series(800) { 600.0 },
            MacroRawSeries.HASH_RATE.code to series(800) { 1e9 + it * 1e6 },
        )
        val summaries = MacroIndicatorId.entries.mapNotNull { id ->
            MacroStats.summarize(id, MacroStats.seriesFor(id, raw))
        }
        val env = MacroStats.layerScore(MarketLayer.ENVIRONMENT, summaries)!!
        val real = MacroStats.layerScore(MarketLayer.REAL, summaries)!!
        assertEquals(3, env.used)
        assertEquals(3, real.used)
        assertTrue(env.score in 0.0..100.0)
        assertTrue(real.score in 0.0..100.0)
        assertNull(MacroStats.layerScore(MarketLayer.TREND, summaries))
    }

    @Test
    fun `state labels follow layer-specific bands`() {
        assertEquals(R.string.mkt_state_env_very_low, MacroStats.environmentStateRes(20.0))
        assertEquals(R.string.mkt_state_env_low, MacroStats.environmentStateRes(40.0))
        assertEquals(R.string.mkt_state_env_neutral, MacroStats.environmentStateRes(59.9))
        assertEquals(R.string.mkt_state_env_high, MacroStats.environmentStateRes(60.0))
        assertEquals(R.string.mkt_state_env_very_high, MacroStats.environmentStateRes(80.0))

        assertEquals(R.string.mkt_state_real_very_low, MacroStats.realStateRes(20.0))
        assertEquals(R.string.mkt_state_real_high, MacroStats.realStateRes(79.9))
        assertEquals(R.string.mkt_state_real_very_high, MacroStats.realStateRes(80.0))

        assertEquals(R.string.mkt_state_trend_up, MacroStats.trendStateRes(3, 3))
        assertEquals(R.string.mkt_state_trend_down, MacroStats.trendStateRes(0, 3))
        assertEquals(R.string.mkt_state_trend_mixed, MacroStats.trendStateRes(2, 3))
    }

    @Test
    fun `components normalize copper and gold to base 100`() {
        val raw = mapOf(
            MacroRawSeries.COPPER.code to listOf(SeriesPoint(1, 200.0), SeriesPoint(2, 220.0)),
            MacroRawSeries.GOLD.code to listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 90.0)),
        )
        val comps = MacroStats.components(MacroIndicatorId.COPPER_GOLD, raw, anchorDay = 2, range = MacroRange.ALL)
        assertEquals(2, comps.size)
        assertEquals(100.0, comps[0].points.first().value, 1e-9)
        assertEquals(110.0, comps[0].points.last().value, 1e-9)
        assertEquals(10.0, comps[0].changePct, 1e-9)
        assertEquals(-10.0, comps[1].changePct, 1e-9)
    }

    @Test
    fun `components for food include three crops`() {
        val raw = mapOf(
            MacroRawSeries.SOYBEAN.code to listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 110.0)),
            MacroRawSeries.CORN.code to listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 105.0)),
            MacroRawSeries.WHEAT.code to listOf(SeriesPoint(1, 100.0), SeriesPoint(2, 95.0)),
        )
        val comps = MacroStats.components(MacroIndicatorId.FOOD_BASKET, raw, anchorDay = 2, range = MacroRange.ALL)
        assertEquals(3, comps.size)
        assertEquals(10.0, comps[0].changePct, 1e-9)
        assertEquals(5.0, comps[1].changePct, 1e-9)
        assertEquals(-5.0, comps[2].changePct, 1e-9)
    }

    @Test
    fun `detail builds positions, chart and since year`() {
        val raw = mapOf(
            PriceSeriesId.SPX.code to series(900) { 100.0 + it * 0.1 },
        )
        val detail = MacroStats.detail(MacroIndicatorId.SPX_TREND, raw, MacroRange.Y5)!!
        assertEquals(MacroRange.Y5, detail.range)
        assertEquals(3, detail.positions.size)
        assertNotNull(detail.chart)
        assertNotNull(detail.rangeStats)
        assertTrue(detail.sinceYear in 1990..2030)
        assertTrue(detail.components.isEmpty())
    }

    @Test
    fun `detail supports one year and all ranges`() {
        val raw = mapOf(
            MacroRawSeries.T10Y2Y.code to series(2_000) { i -> -1.0 + i * 0.001 },
        )
        val y1 = MacroStats.detail(MacroIndicatorId.TERM_SPREAD, raw, MacroRange.Y1)!!
        val all = MacroStats.detail(MacroIndicatorId.TERM_SPREAD, raw, MacroRange.ALL)!!
        assertEquals(366, y1.rangeStats!!.count)
        assertEquals(2_000, all.rangeStats!!.count)
        assertEquals(MacroRange.Y5, MacroRange.DEFAULT)
    }

    @Test
    fun `detail returns null for empty series`() {
        assertNull(MacroStats.detail(MacroIndicatorId.TERM_SPREAD, emptyMap(), MacroRange.Y5))
    }
}
