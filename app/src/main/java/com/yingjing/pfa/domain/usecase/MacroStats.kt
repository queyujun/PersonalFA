package com.yingjing.pfa.domain.usecase

import androidx.annotation.StringRes
import com.yingjing.pfa.R
import com.yingjing.pfa.domain.model.FearIndexId
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.MacroRawSeries
import com.yingjing.pfa.domain.model.MarketLayer
import com.yingjing.pfa.domain.model.PriceSeriesId
import com.yingjing.pfa.domain.model.SeriesPoint
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/** 宏观详情区间（默认 5 年；1 年窗口对宏观指标过窄）。 */
enum class MacroRange(@StringRes val labelRes: Int, val days: Long?) {
    Y1(R.string.mkt_range_y1, 366),
    Y5(R.string.mkt_range_y5, 1_827),
    ALL(R.string.mkt_range_all, null),
    ;

    companion object {
        val DEFAULT = Y5
    }
}

/** 宏观指标的「位置」窗口（详情页三档）。 */
enum class MacroWindow(val days: Long?) {
    Y1(366),
    Y5(1_827),
    ALL(null),
}

enum class MacroLevel { VERY_LOW, LOW, NEUTRAL, HIGH, VERY_HIGH }

data class MacroPosition(val window: MacroWindow, val stats: WindowStats)

data class MacroSummary(
    val id: MacroIndicatorId,
    val latest: SeriesPoint,
    val previous: SeriesPoint?,
    val oneYear: WindowStats,
    val fiveYear: WindowStats,
    /** 水平值的 5 年分位（用于卡片轨道展示；趋势层为偏离度分位）。 */
    val levelPct: Double,
    /** 计入层综合分的方向统一分位（期限利差取 100 − 水平分位；算力取同比分位）。 */
    val positionPct: Double,
    val yoy: Double? = null,
    val yoyPct: Double? = null,
    /** 近 1 年迷你走势（抽样 ≤60 点）。 */
    val spark: List<Double> = emptyList(),
    /** 序列起始年份（详情页「全部」文案）。 */
    val sinceYear: Int = 0,
    /** 期限利差近 5 年倒挂天数（仅该指标非 null）。 */
    val invertedDays5y: Int? = null,
) {
    val change: Double? get() = previous?.let { latest.value - it.value }
    val changePct: Double? get() = previous?.takeIf { it.value != 0.0 }?.let { (latest.value - it.value) / it.value * 100.0 }

    /** 卡片轨道应展示的分位：算力看同比增速，其余看水平。 */
    val trackPct: Double get() = if (id == MacroIndicatorId.HASH_RATE) (yoyPct ?: levelPct) else levelPct
}

data class MacroLayerScore(val score: Double, val used: Int, val total: Int)

data class MacroComponent(
    @StringRes val labelRes: Int,
    val points: List<SeriesPoint>,
    val changePct: Double,
)

data class MacroDetailContent(
    val id: MacroIndicatorId,
    val summary: MacroSummary,
    val positions: List<MacroPosition>,
    val range: MacroRange,
    val rangeStats: WindowStats?,
    val chart: List<SeriesPoint>?,
    val components: List<MacroComponent>,
    val sinceYear: Int,
)

/**
 * 宏观指标的派生计算与统计（纯函数，无 Android 依赖）。
 *
 * 派生序列全部由本地缓存计算，不产生额外网络请求：
 * 铜金比 = 伦铜 ÷ 纽约金；粮食篮子 = 三品种日对数收益等权累乘；趋势 = 相对 200 日均线偏离。
 */
object MacroStats {

    const val ONE_YEAR_DAYS: Long = 366
    const val FIVE_YEAR_DAYS: Long = 1_827

    fun percentileOf(values: List<Double>, current: Double): Double {
        if (values.isEmpty()) return 50.0
        var below = 0
        var equal = 0
        values.forEach {
            when {
                it < current -> below++
                it == current -> equal++
            }
        }
        return (below + 0.5 * equal) / values.size * 100.0
    }

    fun window(points: List<SeriesPoint>, anchorDay: Long, days: Long?): List<SeriesPoint> {
        if (days == null) return points.filter { it.epochDay <= anchorDay }
        val from = anchorDay - days + 1
        return points.filter { it.epochDay in from..anchorDay }
    }

    fun stats(window: List<SeriesPoint>): WindowStats? {
        if (window.isEmpty()) return null
        val values = window.map { it.value }
        val sorted = values.sorted()
        return WindowStats(
            count = values.size,
            min = sorted.first(),
            max = sorted.last(),
            mean = values.average(),
            median = FearIndexStats.quantile(sorted, 0.5),
            p25 = FearIndexStats.quantile(sorted, 0.25),
            p75 = FearIndexStats.quantile(sorted, 0.75),
            percentile = percentileOf(values, window.last().value),
        )
    }

    /** 按指标定义从原始缓存解析出可绘制的序列（已处理单位与派生）。 */
    fun seriesFor(id: MacroIndicatorId, raw: Map<String, List<SeriesPoint>>): List<SeriesPoint> =
        when (id) {
            MacroIndicatorId.TERM_SPREAD -> raw[MacroRawSeries.T10Y2Y.code].orEmpty()
            MacroIndicatorId.CREDIT_SPREAD -> raw[MacroRawSeries.BAA_SPREAD.code].orEmpty()
            MacroIndicatorId.FIN_CONDITIONS -> raw[MacroRawSeries.NFCI.code].orEmpty()
            MacroIndicatorId.COPPER_GOLD ->
                MacroDerived.ratio(
                    raw[MacroRawSeries.COPPER.code].orEmpty(),
                    raw[MacroRawSeries.GOLD.code].orEmpty(),
                )
            MacroIndicatorId.FOOD_BASKET -> MacroDerived.basket(
                MacroRawSeries.FOOD_BASKET.map { raw[it.code].orEmpty() },
            )
            MacroIndicatorId.HASH_RATE ->
                raw[MacroRawSeries.HASH_RATE.code].orEmpty().map { it.copy(value = it.value / 1e6) }
            MacroIndicatorId.VIX_TERM ->
                MacroDerived.ratio(
                    raw[FearIndexId.VIX.code].orEmpty(),
                    raw[MacroRawSeries.VIX3M.code].orEmpty(),
                )
            MacroIndicatorId.SPX_TREND ->
                MacroDerived.deviation200(raw[PriceSeriesId.SPX.code].orEmpty())
            MacroIndicatorId.BTC_TREND ->
                MacroDerived.deviation200(raw[PriceSeriesId.BTC.code].orEmpty())
            MacroIndicatorId.HASH_TREND ->
                MacroDerived.deviation200(raw[MacroRawSeries.HASH_RATE.code].orEmpty())
        }

    fun summarize(id: MacroIndicatorId, series: List<SeriesPoint>): MacroSummary? {
        val latest = series.lastOrNull() ?: return null
        val oneYear = stats(window(series, latest.epochDay, ONE_YEAR_DAYS)) ?: return null
        val fiveYear = stats(window(series, latest.epochDay, FIVE_YEAR_DAYS)) ?: oneYear
        val yoySeries = MacroDerived.yoy(series)
        val yoy = yoySeries.lastOrNull()?.value
        val yoyPct = yoySeries.lastOrNull()?.let { last ->
            stats(window(yoySeries, last.epochDay, FIVE_YEAR_DAYS))?.percentile
        }
        val levelPct = fiveYear.percentile
        val positionPct = when (id.role) {
            com.yingjing.pfa.domain.model.CompositeRole.LEVEL -> levelPct
            com.yingjing.pfa.domain.model.CompositeRole.LEVEL_INVERTED -> 100.0 - levelPct
            com.yingjing.pfa.domain.model.CompositeRole.YOY -> yoyPct ?: levelPct
            com.yingjing.pfa.domain.model.CompositeRole.NONE -> levelPct
        }
        val oneYearPoints = window(series, latest.epochDay, ONE_YEAR_DAYS)
        return MacroSummary(
            id = id,
            latest = latest,
            previous = series.getOrNull(series.lastIndex - 1),
            oneYear = oneYear,
            fiveYear = fiveYear,
            levelPct = levelPct,
            positionPct = positionPct,
            yoy = yoy,
            yoyPct = yoyPct,
            spark = FearIndexStats.downsample(oneYearPoints, 60).map { it.value },
            sinceYear = java.time.LocalDate.ofEpochDay(series.first().epochDay).year,
            invertedDays5y = if (id == MacroIndicatorId.TERM_SPREAD) {
                window(series, latest.epochDay, FIVE_YEAR_DAYS).count { it.value < 0 }
            } else {
                null
            },
        )
    }

    /** 某一层的综合分（不含情绪层：情绪层复用恐慌指数的综合温度）。 */
    fun layerScore(layer: MarketLayer, summaries: List<MacroSummary>): MacroLayerScore? {
        val relevant = summaries.filter { it.id.layer == layer && it.id.role != com.yingjing.pfa.domain.model.CompositeRole.NONE }
        if (relevant.isEmpty()) return null
        val expected = MacroIndicatorId.ofLayer(layer).count { it.role != com.yingjing.pfa.domain.model.CompositeRole.NONE }
        return MacroLayerScore(relevant.map { it.positionPct }.average(), relevant.size, expected)
    }

    fun levelFor(score: Double): MacroLevel = when {
        score <= 20.0 -> MacroLevel.VERY_LOW
        score <= 40.0 -> MacroLevel.LOW
        score < 60.0 -> MacroLevel.NEUTRAL
        score < 80.0 -> MacroLevel.HIGH
        else -> MacroLevel.VERY_HIGH
    }

    @StringRes
    fun environmentStateRes(score: Double): Int = when (levelFor(score)) {
        MacroLevel.VERY_LOW -> R.string.mkt_state_env_very_low
        MacroLevel.LOW -> R.string.mkt_state_env_low
        MacroLevel.NEUTRAL -> R.string.mkt_state_env_neutral
        MacroLevel.HIGH -> R.string.mkt_state_env_high
        MacroLevel.VERY_HIGH -> R.string.mkt_state_env_very_high
    }

    @StringRes
    fun realStateRes(score: Double): Int = when (levelFor(score)) {
        MacroLevel.VERY_LOW -> R.string.mkt_state_real_very_low
        MacroLevel.LOW -> R.string.mkt_state_real_low
        MacroLevel.NEUTRAL -> R.string.mkt_state_real_neutral
        MacroLevel.HIGH -> R.string.mkt_state_real_high
        MacroLevel.VERY_HIGH -> R.string.mkt_state_real_very_high
    }

    @StringRes
    fun trendStateRes(above: Int, total: Int): Int = when {
        above >= total -> R.string.mkt_state_trend_up
        above <= 0 -> R.string.mkt_state_trend_down
        else -> R.string.mkt_state_trend_mixed
    }

    /** 详情页三档位置。 */
    fun positions(series: List<SeriesPoint>): List<MacroPosition> {
        val anchor = series.lastOrNull()?.epochDay ?: return emptyList()
        return MacroWindow.entries.mapNotNull { w ->
            stats(window(series, anchor, w.days))?.let { MacroPosition(w, it) }
        }
    }

    /** 详情页内容；序列为空返回 null。 */
    fun detail(id: MacroIndicatorId, raw: Map<String, List<SeriesPoint>>, range: MacroRange): MacroDetailContent? {
        val series = seriesFor(id, raw)
        val summary = summarize(id, series) ?: return null
        val anchor = summary.latest.epochDay
        val rangePoints = window(series, anchor, range.days)
        val components = components(id, raw, anchor, range)
        return MacroDetailContent(
            id = id,
            summary = summary,
            positions = positions(series),
            range = range,
            rangeStats = stats(rangePoints),
            chart = if (rangePoints.size >= 2) FearIndexStats.downsample(rangePoints, 800) else null,
            components = components,
            sinceYear = java.time.LocalDate.ofEpochDay(series.first().epochDay).year,
        )
    }

    /** 分项（铜/金、粮食三品种），归一化到区间首日 = 100。 */
    fun components(
        id: MacroIndicatorId,
        raw: Map<String, List<SeriesPoint>>,
        anchorDay: Long,
        range: MacroRange,
    ): List<MacroComponent> {
        val specs: List<Pair<Int, List<SeriesPoint>>> = when (id) {
            MacroIndicatorId.COPPER_GOLD -> listOf(
                R.string.mi_cg_copper to raw[MacroRawSeries.COPPER.code].orEmpty(),
                R.string.mi_cg_gold to raw[MacroRawSeries.GOLD.code].orEmpty(),
            )
            MacroIndicatorId.FOOD_BASKET -> listOf(
                R.string.mi_food_soy to raw[MacroRawSeries.SOYBEAN.code].orEmpty(),
                R.string.mi_food_corn to raw[MacroRawSeries.CORN.code].orEmpty(),
                R.string.mi_food_wheat to raw[MacroRawSeries.WHEAT.code].orEmpty(),
            )
            else -> return emptyList()
        }
        return specs.mapNotNull { (labelRes, points) ->
            val windowPoints = window(points, anchorDay, range.days)
            val normalized = MacroDerived.normalize(windowPoints)
            if (normalized.size < 2) return@mapNotNull null
            val change = (normalized.last().value / normalized.first().value - 1) * 100
            MacroComponent(labelRes, normalized, change)
        }
    }
}

/** 派生序列（纯函数）。 */
object MacroDerived {

    fun ratio(a: List<SeriesPoint>, b: List<SeriesPoint>): List<SeriesPoint> {
        if (a.isEmpty() || b.isEmpty()) return emptyList()
        val bMap = b.associate { it.epochDay to it.value }
        return a.mapNotNull { p ->
            val other = bMap[p.epochDay] ?: return@mapNotNull null
            if (other == 0.0) null else SeriesPoint(p.epochDay, p.value / other)
        }.sortedBy { it.epochDay }
    }

    /**
     * 粮食篮子：取三品种共同交易日，日对数收益等权平均后累乘，基期 100。
     * 任一品种缺数据的日子跳过（不影响已累积的指数）。
     */
    fun basket(components: List<List<SeriesPoint>>): List<SeriesPoint> {
        if (components.size < 1) return emptyList()
        val maps = components.map { c -> c.associate { it.epochDay to it.value } }
        val common = maps.map { it.keys }.reduce { acc, keys -> acc intersect keys }.sorted()
        if (common.size < 2) return emptyList()
        var index = 100.0
        val out = mutableListOf(SeriesPoint(common.first(), index))
        for (i in 1 until common.size) {
            val prev = common[i - 1]
            val cur = common[i]
            val returns = maps.mapNotNull { m ->
                val a = m[prev] ?: return@mapNotNull null
                val b = m[cur] ?: return@mapNotNull null
                if (a <= 0 || b <= 0) null else ln(b / a)
            }
            if (returns.isNotEmpty()) index *= exp(returns.average())
            out += SeriesPoint(cur, index)
        }
        return out
    }

    /** 相对 200 日均线的偏离（%）；前 199 个点没有均线，直接省略。 */
    fun deviation200(series: List<SeriesPoint>): List<SeriesPoint> {
        if (series.size < 200) return emptyList()
        return (199 until series.size).map { i ->
            val window = series.subList(i - 199, i + 1)
            val mean = window.sumOf { it.value } / 200.0
            val dev = if (mean == 0.0) 0.0 else (series[i].value / mean - 1) * 100
            SeriesPoint(series[i].epochDay, dev)
        }
    }

    /** 同比（%）：按 365 天前最近的值计算；没有对应历史则跳过。 */
    fun yoy(series: List<SeriesPoint>): List<SeriesPoint> {
        val map = series.associate { it.epochDay to it.value }
        return series.mapNotNull { p ->
            val past = map[p.epochDay - 365] ?: return@mapNotNull null
            if (past == 0.0) null else SeriesPoint(p.epochDay, (p.value / past - 1) * 100)
        }
    }

    /** 归一化到首日 = 100；首日 ≤0 返回空。 */
    fun normalize(series: List<SeriesPoint>): List<SeriesPoint> {
        val first = series.firstOrNull()?.value ?: return emptyList()
        if (first <= 0) return emptyList()
        return series.map { SeriesPoint(it.epochDay, it.value / first * 100) }
    }
}
