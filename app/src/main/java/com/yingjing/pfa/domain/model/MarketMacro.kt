package com.yingjing.pfa.domain.model

import androidx.annotation.StringRes
import com.yingjing.pfa.R

/**
 * 市场状态四层仪表盘的层级（顺序即展示顺序）。
 *
 * - [ENVIRONMENT] 环境与流动性：越高 = 越紧。
 * - [REAL] 实体经济：越高 = 越热。
 * - [SENTIMENT] 人心与情绪：越高 = 越恐慌（复用恐慌指数页的 6 个指标 + VIX 期限结构）。
 * - [TREND] 结构与趋势：不合成 0–100 分，只显示各标的相对 200 日线的位置。
 */
enum class MarketLayer(
    @StringRes val titleRes: Int,
    @StringRes val hintRes: Int,
) {
    ENVIRONMENT(R.string.mkt_layer_env, R.string.mkt_layer_env_hint),
    REAL(R.string.mkt_layer_real, R.string.mkt_layer_real_hint),
    SENTIMENT(R.string.mkt_layer_sent, R.string.mkt_layer_sent_hint),
    TREND(R.string.mkt_layer_trend, R.string.mkt_layer_trend_hint),
}

/**
 * 指标如何计入层综合分（「越高越紧 / 越热 / 越恐慌」方向统一后的分位）。
 *
 * - [LEVEL]：直接用水平值的 5 年分位。
 * - [LEVEL_INVERTED]：100 − 水平分位（如期限利差：越平越紧）。
 * - [YOY]：用同比增速的 5 年分位（如算力：绝对水平长期单边上涨，看增速更有意义）。
 * - [NONE]：不计入综合分（趋势层 / 情绪层期限结构仅展示）。
 */
enum class CompositeRole { LEVEL, LEVEL_INVERTED, YOY, NONE }

/**
 * 详情页图表的参考线类型。
 *
 * - [ZERO]：画零轴并把负值区染色（利差倒挂、跌破 200 日线）。
 * - [BASE_100]：画基期 100 虚线（粮食篮子）。
 * - [ONE]：画 1.0 虚线（VIX/VIX3M：>1 = 急性恐慌，近月高于远月）。
 * - [NONE]：只画分位带。
 */
enum class ReferenceLine { ZERO, BASE_100, ONE, NONE }

/** 原始序列的抓取方式。 */
enum class RawSource { FRED_SIGNED, CBOE, SINA_FUTURES, BLOCKCHAIN }

/**
 * 原始序列（实际从网络抓取并存入 `market_series_points`）。
 *
 * @property code 稳定存储键。
 * @property source 抓取方式。
 * @property sourceId 数据源内的标识（FRED series id / CBOE 文件名 / 新浪品种代码）。
 */
enum class MacroRawSeries(val code: String, val source: RawSource, val sourceId: String) {
    /** 10Y − 2Y 期限利差（FRED T10Y2Y，日，%）。 */
    T10Y2Y("mc_t10y2y", RawSource.FRED_SIGNED, "T10Y2Y"),

    /**
     * 穆迪 Baa 公司债 − 10 年美债利差（FRED BAA10Y，日，%，1986 起）。
     * 不用高收益债利差 BAMLH0A0HYM2：ICE 授权限制，FRED 只提供最近 3 年，无法算 5 年分位。
     */
    BAA_SPREAD("mc_baa10y", RawSource.FRED_SIGNED, "BAA10Y"),

    /** 芝加哥联储全国金融条件指数（FRED NFCI，周，正值 = 偏紧）。 */
    NFCI("mc_nfci", RawSource.FRED_SIGNED, "NFCI"),

    /** 伦铜连续（新浪国际期货 CAD，日，美元/吨）。 */
    COPPER("mc_copper", RawSource.SINA_FUTURES, "CAD"),

    /** 纽约金连续（新浪国际期货 GC，日，美元/盎司）。 */
    GOLD("mc_gold", RawSource.SINA_FUTURES, "GC"),

    /** 美豆连续（新浪国际期货 S，日）。 */
    SOYBEAN("mc_soybean", RawSource.SINA_FUTURES, "S"),

    /** 美玉米连续（新浪国际期货 C，日）。 */
    CORN("mc_corn", RawSource.SINA_FUTURES, "C"),

    /** 美小麦连续（新浪国际期货 W，日）。 */
    WHEAT("mc_wheat", RawSource.SINA_FUTURES, "W"),

    /** BTC 全网哈希率（blockchain.info，日，TH/s）。 */
    HASH_RATE("mc_hash", RawSource.BLOCKCHAIN, ""),

    /** CBOE VIX3M（3 个月期限 VIX，日）。 */
    VIX3M("mc_vix3m", RawSource.CBOE, "VIX3M"),
    ;

    companion object {
        /** 粮食篮子三品种（等权）。 */
        val FOOD_BASKET: List<MacroRawSeries> = listOf(SOYBEAN, CORN, WHEAT)
    }
}

/**
 * 四层仪表盘中新增的宏观指标（恐慌指数页原有 6 个指标通过 [FearIndexId] 复用，不在此重复定义）。
 *
 * @property code 稳定键（导航参数）。
 * @property unitRes 数值单位后缀（如 `%`、`EH/s`），无单位为 null。
 * @property decimals 主值小数位。
 * @property sinceRes 详情页「数据起点」说明。
 */
enum class MacroIndicatorId(
    val code: String,
    val layer: MarketLayer,
    val role: CompositeRole,
    val reference: ReferenceLine,
    @StringRes val nameRes: Int,
    @StringRes val subtitleRes: Int,
    @StringRes val explainRes: Int,
    @StringRes val sourceRes: Int,
    @StringRes val unitRes: Int?,
    val decimals: Int,
) {
    TERM_SPREAD(
        "mi_term_spread", MarketLayer.ENVIRONMENT, CompositeRole.LEVEL_INVERTED, ReferenceLine.ZERO,
        R.string.mi_term_name, R.string.mi_term_sub, R.string.mi_term_explain, R.string.mi_src_fred_daily,
        R.string.mi_unit_pct, 2,
    ),
    CREDIT_SPREAD(
        "mi_credit_spread", MarketLayer.ENVIRONMENT, CompositeRole.LEVEL, ReferenceLine.NONE,
        R.string.mi_hy_name, R.string.mi_hy_sub, R.string.mi_hy_explain, R.string.mi_src_fred_daily,
        R.string.mi_unit_pct, 2,
    ),
    FIN_CONDITIONS(
        "mi_nfci", MarketLayer.ENVIRONMENT, CompositeRole.LEVEL, ReferenceLine.ZERO,
        R.string.mi_nfci_name, R.string.mi_nfci_sub, R.string.mi_nfci_explain, R.string.mi_src_fred_weekly,
        null, 2,
    ),
    COPPER_GOLD(
        "mi_copper_gold", MarketLayer.REAL, CompositeRole.LEVEL, ReferenceLine.NONE,
        R.string.mi_cg_name, R.string.mi_cg_sub, R.string.mi_cg_explain, R.string.mi_src_sina_futures,
        null, 2,
    ),
    FOOD_BASKET(
        "mi_food", MarketLayer.REAL, CompositeRole.LEVEL, ReferenceLine.BASE_100,
        R.string.mi_food_name, R.string.mi_food_sub, R.string.mi_food_explain, R.string.mi_src_sina_futures,
        null, 1,
    ),
    HASH_RATE(
        "mi_hash", MarketLayer.REAL, CompositeRole.YOY, ReferenceLine.NONE,
        R.string.mi_hash_name, R.string.mi_hash_sub, R.string.mi_hash_explain, R.string.mi_src_blockchain,
        R.string.mi_unit_ehs, 0,
    ),
    VIX_TERM(
        "mi_vix_term", MarketLayer.SENTIMENT, CompositeRole.NONE, ReferenceLine.ONE,
        R.string.mi_vt_name, R.string.mi_vt_sub, R.string.mi_vt_explain, R.string.mi_src_cboe,
        null, 2,
    ),
    SPX_TREND(
        "mi_spx_trend", MarketLayer.TREND, CompositeRole.NONE, ReferenceLine.ZERO,
        R.string.mi_spx_trend_name, R.string.mi_trend_sub, R.string.mi_trend_explain, R.string.mi_src_local,
        R.string.mi_unit_pct, 1,
    ),
    BTC_TREND(
        "mi_btc_trend", MarketLayer.TREND, CompositeRole.NONE, ReferenceLine.ZERO,
        R.string.mi_btc_trend_name, R.string.mi_trend_sub, R.string.mi_trend_explain, R.string.mi_src_local,
        R.string.mi_unit_pct, 1,
    ),
    HASH_TREND(
        "mi_hash_trend", MarketLayer.TREND, CompositeRole.NONE, ReferenceLine.ZERO,
        R.string.mi_hash_trend_name, R.string.mi_trend_sub, R.string.mi_trend_explain, R.string.mi_src_local,
        R.string.mi_unit_pct, 1,
    ),
    ;

    /** 计算该指标所需的原始序列存储键（含复用恐慌指数页已缓存的价格序列）。 */
    val inputCodes: List<String>
        get() = when (this) {
            TERM_SPREAD -> listOf(MacroRawSeries.T10Y2Y.code)
            CREDIT_SPREAD -> listOf(MacroRawSeries.BAA_SPREAD.code)
            FIN_CONDITIONS -> listOf(MacroRawSeries.NFCI.code)
            COPPER_GOLD -> listOf(MacroRawSeries.COPPER.code, MacroRawSeries.GOLD.code)
            FOOD_BASKET -> MacroRawSeries.FOOD_BASKET.map { it.code }
            HASH_RATE -> listOf(MacroRawSeries.HASH_RATE.code)
            VIX_TERM -> listOf(FearIndexId.VIX.code, MacroRawSeries.VIX3M.code)
            SPX_TREND -> listOf(PriceSeriesId.SPX.code)
            BTC_TREND -> listOf(PriceSeriesId.BTC.code)
            HASH_TREND -> listOf(MacroRawSeries.HASH_RATE.code)
        }

    companion object {
        fun fromCode(code: String?): MacroIndicatorId? = entries.firstOrNull { it.code == code }

        /** 全部指标需要的原始序列（去重）。 */
        val ALL_INPUT_CODES: List<String> get() = entries.flatMap { it.inputCodes }.distinct()

        fun ofLayer(layer: MarketLayer): List<MacroIndicatorId> = entries.filter { it.layer == layer }
    }
}
