package com.yingjing.pfa.ui.screens.market

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.yingjing.pfa.domain.model.FearIndexId
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MacroRawSeries
import com.yingjing.pfa.domain.model.PriceSeriesId
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.MacroRefreshOutcome
import com.yingjing.pfa.domain.repository.MacroRefreshResult
import com.yingjing.pfa.domain.repository.SentimentRefreshOutcome
import com.yingjing.pfa.domain.repository.SentimentRefreshResult
import com.yingjing.pfa.domain.usecase.MacroRange
import com.yingjing.pfa.fakes.FakeMarketMacroRepository
import com.yingjing.pfa.fakes.FakeMarketSentimentRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class MarketDashboardViewModelTest {

    private val macro = FakeMarketMacroRepository()
    private val sentiment = FakeMarketSentimentRepository()
    private val today = LocalDate.now(ZoneOffset.UTC).toEpochDay()

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        seedAll()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun series(n: Int, f: (Int) -> Double): List<SeriesPoint> =
        (0 until n).map { SeriesPoint(today - (n - 1 - it), f(it)) }

    private fun seedAll() {
        macro.seed(MacroRawSeries.T10Y2Y.code, series(800) { -0.5 + it * 0.001 })
        macro.seed(MacroRawSeries.BAA_SPREAD.code, series(800) { 1.5 })
        macro.seed(MacroRawSeries.NFCI.code, series(800) { -0.4 })
        macro.seed(MacroRawSeries.COPPER.code, series(800) { 120.0 })
        macro.seed(MacroRawSeries.GOLD.code, series(800) { 120.0 })
        macro.seed(MacroRawSeries.SOYBEAN.code, series(800) { 1000.0 + it % 20 })
        macro.seed(MacroRawSeries.CORN.code, series(800) { 400.0 + it % 10 })
        macro.seed(MacroRawSeries.WHEAT.code, series(800) { 500.0 + it % 15 })
        macro.seed(MacroRawSeries.HASH_RATE.code, series(900) { 1e9 + it * 1e6 })
        macro.seed(MacroRawSeries.VIX3M.code, series(800) { 20.0 })
        // VIX 期限结构需要 VIX 本身；该序列由恐慌仓库抓取，但宏观仓库的 inputCodes 也会读它。
        macro.seed(FearIndexId.VIX.code, series(420) { 16.0 + it % 5 })
        macro.seed(PriceSeriesId.SPX.code, series(500) { 4_000.0 + it })
        macro.seed(PriceSeriesId.BTC.code, series(500) { 60_000.0 + it })
        FearIndexId.entries.forEachIndexed { index, id ->
            val base = when (id) {
                FearIndexId.VIX -> 16.0
                FearIndexId.VXN -> 24.0
                FearIndexId.VVIX -> 90.0
                FearIndexId.CRYPTO_FNG -> 13.0
                FearIndexId.GVZ -> 28.0
                FearIndexId.OVX -> 45.0
            }
            sentiment.seed(id.code, series(420) { base + (it % 5) + index * 0.1 })
        }
    }

    private fun vm() = MarketDashboardViewModel(macro, sentiment)

    @Test
    fun `dashboard composes four layers and composites`() = runTest {
        val vm = vm()
        vm.uiState.test {
            var state = awaitItem()
            while (!state.loaded) state = awaitItem()
            assertEquals(MacroIndicatorId.ofLayer(com.yingjing.pfa.domain.model.MarketLayer.ENVIRONMENT).size, state.environment.size)
            assertEquals(MacroIndicatorId.ofLayer(com.yingjing.pfa.domain.model.MarketLayer.REAL).size, state.real.size)
            assertEquals(FearIndexId.entries.size, state.sentiment.size)
            assertEquals(3, state.trend.size)
            assertEquals(3, state.envScore!!.used)
            assertEquals(3, state.realScore!!.used)
            assertNotNull(state.sentimentScore)
            assertNotNull(state.vixTerm)
            assertTrue(state.trendAbove in 0..3)
            assertEquals(3, state.trendTotal)
            assertNotNull(state.asOfDay)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `refreshIfStale refreshes both repositories without forcing`() = runTest {
        val vm = vm()
        vm.uiState.first { it.loaded }
        vm.refreshIfStale()
        assertEquals(listOf(false), macro.refreshCalls)
        assertEquals(listOf(false), sentiment.refreshCalls)
    }

    @Test
    fun `refreshNow forces both and emits combined result`() = runTest {
        val vm = vm()
        vm.uiState.first { it.loaded }
        macro.nextResult = MacroRefreshResult(MacroRefreshOutcome.PARTIAL, setOf(MacroRawSeries.COPPER.code))
        sentiment.nextResult = SentimentRefreshResult(SentimentRefreshOutcome.REFRESHED)
        vm.refreshEvents.test {
            vm.refreshNow()
            val result = awaitItem()
            assertEquals(MarketRefreshOutcome.PARTIAL, result.outcome)
            assertTrue(MacroRawSeries.COPPER.code in result.failedCodes)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(true), macro.refreshCalls)
        assertEquals(listOf(true), sentiment.refreshCalls)
    }

    @Test
    fun `both failed maps to failed`() = runTest {
        val vm = vm()
        vm.uiState.first { it.loaded }
        macro.nextResult = MacroRefreshResult(MacroRefreshOutcome.FAILED, setOf("a"))
        sentiment.nextResult = SentimentRefreshResult(SentimentRefreshOutcome.FAILED, setOf("b"))
        vm.refreshEvents.test {
            vm.refreshNow()
            assertEquals(MarketRefreshOutcome.FAILED, awaitItem().outcome)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `detail defaults to five years and exposes components`() = runTest {
        val vm = MacroDetailViewModel(
            SavedStateHandle(mapOf(MacroDetailViewModel.ARG_ID to MacroIndicatorId.COPPER_GOLD.code)),
            macro,
            sentiment,
        )
        vm.uiState.test {
            var state = awaitItem()
            while (state.content == null) state = awaitItem()
            assertEquals(MacroRange.Y5, state.range)
            assertEquals(2, state.content!!.components.size)
            assertNotNull(state.content!!.chart)
            vm.selectRange(MacroRange.Y1)
            while (state.range != MacroRange.Y1) state = awaitItem()
            assertEquals(MacroRange.Y1, state.content!!.range)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `detail unknown id is loaded but empty`() = runTest {
        val vm = MacroDetailViewModel(
            SavedStateHandle(mapOf(MacroDetailViewModel.ARG_ID to "mi_nope")),
            macro,
            sentiment,
        )
        val state = vm.uiState.value
        assertTrue(state.loaded)
        assertNull(state.id)
        assertNull(state.content)
    }

    @Test
    fun `detail refresh emits macro result`() = runTest {
        val vm = MacroDetailViewModel(
            SavedStateHandle(mapOf(MacroDetailViewModel.ARG_ID to MacroIndicatorId.TERM_SPREAD.code)),
            macro,
            sentiment,
        )
        vm.refreshEvents.test {
            vm.refreshNow()
            assertEquals(MacroRefreshOutcome.REFRESHED, awaitItem().outcome)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
