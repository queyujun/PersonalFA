package com.yingjing.pfa.ui.screens.market

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yingjing.pfa.domain.model.FearIndexId
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MarketLayer
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.MacroRefreshOutcome
import com.yingjing.pfa.domain.repository.MarketMacroRepository
import com.yingjing.pfa.domain.repository.MarketSentimentRepository
import com.yingjing.pfa.domain.repository.SentimentRefreshOutcome
import com.yingjing.pfa.domain.usecase.FearIndexStats
import com.yingjing.pfa.domain.usecase.FearSummary
import com.yingjing.pfa.domain.usecase.MacroLayerScore
import com.yingjing.pfa.domain.usecase.MacroStats
import com.yingjing.pfa.domain.usecase.MacroSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject

enum class MarketRefreshOutcome { REFRESHED, PARTIAL, SKIPPED, FAILED }

data class MarketRefreshResult(
    val outcome: MarketRefreshOutcome,
    val failedCodes: Set<String> = emptySet(),
)

data class MarketDashboardUi(
    val environment: List<MacroSummary> = emptyList(),
    val real: List<MacroSummary> = emptyList(),
    val sentiment: List<FearSummary> = emptyList(),
    val vixTerm: MacroSummary? = null,
    val trend: List<MacroSummary> = emptyList(),
    val envScore: MacroLayerScore? = null,
    val realScore: MacroLayerScore? = null,
    val sentimentScore: Double? = null,
    val sentimentUsed: Int = 0,
    val sentimentTotal: Int = FearIndexId.entries.size,
    val trendAbove: Int = 0,
    val trendTotal: Int = 0,
    val asOfDay: Long? = null,
    val refreshing: Boolean = false,
    val failedCodes: Set<String> = emptySet(),
    val loaded: Boolean = false,
)

/**
 * 四层仪表盘 / 总览入口卡共用 ViewModel：同时订阅恐慌指数（情绪层）与宏观原始序列。
 * 宏观取近 5 年 + 余量算分位；情绪沿用近 1 年（与恐慌页一致）。
 */
@HiltViewModel
class MarketDashboardViewModel @Inject constructor(
    private val macroRepository: MarketMacroRepository,
    private val sentimentRepository: MarketSentimentRepository,
) : ViewModel() {

    private val macroFromDay = LocalDate.now(ZoneOffset.UTC).toEpochDay() - MacroStats.FIVE_YEAR_DAYS - 30
    private val fearFromDay = LocalDate.now(ZoneOffset.UTC).toEpochDay() - FearIndexStats.ONE_YEAR_DAYS - 14

    val uiState: StateFlow<MarketDashboardUi> = combine(
        macroRepository.observeSeries(MacroIndicatorId.ALL_INPUT_CODES, macroFromDay),
        sentimentRepository.observeSeries(FearIndexId.entries.map { it.code }, fearFromDay),
        macroRepository.syncState,
        sentimentRepository.syncState,
    ) { macroRaw, fearRaw, macroSync, fearSync ->
        build(macroRaw, fearRaw, macroSync.refreshing || fearSync.refreshing, macroSync.failedCodes + fearSync.failedCodes)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MarketDashboardUi())

    private val _refreshEvents = MutableSharedFlow<MarketRefreshResult>(extraBufferCapacity = 1)
    val refreshEvents: SharedFlow<MarketRefreshResult> = _refreshEvents.asSharedFlow()

    fun refreshIfStale() {
        viewModelScope.launch { macroRepository.refresh(force = false) }
        viewModelScope.launch { sentimentRepository.refresh(force = false) }
    }

    fun refreshNow() {
        viewModelScope.launch {
            val macro = macroRepository.refresh(force = true)
            val fear = sentimentRepository.refresh(force = true)
            _refreshEvents.emit(combineResults(macro.outcome, fear.outcome, macro.failedCodes + fear.failedCodes))
        }
    }

    private fun combineResults(
        macro: MacroRefreshOutcome,
        fear: SentimentRefreshOutcome,
        failed: Set<String>,
    ): MarketRefreshResult {
        val outcome = when {
            macro == MacroRefreshOutcome.FAILED && fear == SentimentRefreshOutcome.FAILED -> MarketRefreshOutcome.FAILED
            macro == MacroRefreshOutcome.PARTIAL || fear == SentimentRefreshOutcome.PARTIAL ||
                macro == MacroRefreshOutcome.FAILED || fear == SentimentRefreshOutcome.FAILED -> MarketRefreshOutcome.PARTIAL
            macro == MacroRefreshOutcome.SKIPPED && fear == SentimentRefreshOutcome.SKIPPED -> MarketRefreshOutcome.SKIPPED
            else -> MarketRefreshOutcome.REFRESHED
        }
        return MarketRefreshResult(outcome, failed)
    }

    private fun build(
        macroRaw: Map<String, List<SeriesPoint>>,
        fearRaw: Map<String, List<SeriesPoint>>,
        refreshing: Boolean,
        failed: Set<String>,
    ): MarketDashboardUi {
        val summaries = MacroIndicatorId.entries.mapNotNull { id ->
            MacroStats.summarize(id, MacroStats.seriesFor(id, macroRaw))
        }
        val sentiment = FearIndexId.entries.mapNotNull { id ->
            FearIndexStats.summarize(id, fearRaw[id.code].orEmpty())
        }
        val composite = FearIndexStats.composite(sentiment)
        val trend = summaries.filter { it.id.layer == MarketLayer.TREND }
        val asOf = buildList {
            summaries.forEach { add(it.latest.epochDay) }
            sentiment.forEach { add(it.latest.epochDay) }
        }.maxOrNull()
        return MarketDashboardUi(
            environment = summaries.filter { it.id.layer == MarketLayer.ENVIRONMENT },
            real = summaries.filter { it.id.layer == MarketLayer.REAL },
            sentiment = sentiment,
            vixTerm = summaries.firstOrNull { it.id == MacroIndicatorId.VIX_TERM },
            trend = trend,
            envScore = MacroStats.layerScore(MarketLayer.ENVIRONMENT, summaries),
            realScore = MacroStats.layerScore(MarketLayer.REAL, summaries),
            sentimentScore = composite?.score,
            sentimentUsed = composite?.used ?: 0,
            sentimentTotal = composite?.total ?: FearIndexId.entries.size,
            trendAbove = trend.count { it.latest.value > 0 },
            trendTotal = trend.size,
            asOfDay = asOf,
            refreshing = refreshing,
            failedCodes = failed,
            loaded = true,
        )
    }
}
