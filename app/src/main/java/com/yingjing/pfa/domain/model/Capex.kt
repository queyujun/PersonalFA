package com.yingjing.pfa.domain.model

import kotlinx.serialization.Serializable

/** 快照来源：自动行情 / AI 更新 / 手动保存 / 云端同步。 */
enum class CapexMethod { AUTO, AI, MANUAL, REMOTE }

/** 指标的溯源信息（云端快照才有；本地抓取为 null）。 */
@Serializable
data class CapexProvenance(
    val kind: String,
    val url: String,
    val title: String? = null,
    val quote: String? = null,
    val retrievedAt: String? = null,
)

/**
 * 单条指标：数值、单位、截至日、来源与产生方式。
 *
 * [method] 是产生方式的原始标记（auto / ai / search / manual / remote）；
 * 旧版本写入的行没有 [confidence]/[stale]/[provenance]，全部有默认值，可直接解码。
 */
@Serializable
data class CapexMetric(
    val value: Double,
    val unit: String,
    val asOf: String,
    val source: String,
    val method: String,
    val note: String? = null,
    val confidence: Double? = null,
    val stale: Boolean = false,
    val provenance: CapexProvenance? = null,
)

/** 四层判读中的一层。AI 只写文字，不改数值。 */
@Serializable
data class CapexLayerNote(
    val summary: String,
    val warnings: List<String> = emptyList(),
)

/** 一次快照的完整内容（存 Room 的 payloadJson）。 */
@Serializable
data class CapexPayload(
    val asOf: String,
    val metrics: Map<String, CapexMetric> = emptyMap(),
    val layers: Map<String, CapexLayerNote> = emptyMap(),
    val warnings: List<String> = emptyList(),
    val aiModel: String? = null,
    val aiUpdatedAt: Long? = null,
    val manualUpdatedAt: Long? = null,
    /** 云端快照的 status（ok / partial / failed）；本地生成的快照为 null。 */
    val remoteStatus: String? = null,
)

/** 快照实体（Room → 领域）。 */
data class CapexSnapshot(
    val id: Long,
    val createdAt: Long,
    val asOfEpochDay: Long,
    val method: CapexMethod,
    val payload: CapexPayload,
)

/** 指标 code：稳定字符串，写库/JSON 均用此值。 */
object CapexMetricCodes {
    const val DGS10 = "dgs10"
    const val BAA10Y = "baa10y"
    const val HY_OAS = "hy_oas"
    const val IG_OAS = "ig_oas"
    const val CRWV = "crwv"
    const val ORCL = "orcl"
    const val HYG = "hyg"
    const val OBDC = "obdc"
    const val ARCC = "arcc"
    const val TOKEN_MEDIAN = "token_median"
    const val TOKEN_MODELS = "token_models"

    const val CLOUD_OPERATING_MARGIN = "cloud_operating_margin"
    const val EX_FRONTIER_ORDER_GROWTH = "ex_frontier_order_growth"
    const val COREWEAVE_YTM = "coreweave_ytm"
    const val PJM_CAPACITY_PRICE = "pjm_capacity_price"
    const val GEV_BACKLOG = "gev_backlog"
    const val EIA_MONTHLY_ADDITIONS = "eia_monthly_additions"

    val auto: List<String> = listOf(
        DGS10, BAA10Y, HY_OAS, IG_OAS, CRWV, ORCL, HYG, OBDC, ARCC, TOKEN_MEDIAN, TOKEN_MODELS,
    )
    val manual: List<String> = listOf(
        CLOUD_OPERATING_MARGIN, EX_FRONTIER_ORDER_GROWTH, COREWEAVE_YTM,
        PJM_CAPACITY_PRICE, GEV_BACKLOG, EIA_MONTHLY_ADDITIONS,
    )
}

/** 自动指标对应的 market_series_points seriesCode（manual 无序列）。 */
object CapexSeriesCodes {
    const val DGS10 = "capex_dgs10"
    const val BAA10Y = "capex_baa10y"
    const val HY_OAS = "capex_hy_oas"
    const val IG_OAS = "capex_ig_oas"
    const val CRWV = "capex_px_crwv"
    const val ORCL = "capex_px_orcl"
    const val HYG = "capex_px_hyg"
    const val OBDC = "capex_px_obdc"
    const val ARCC = "capex_px_arcc"
    const val TOKEN_MEDIAN = "capex_token_median"

    fun of(metricCode: String): String? = when (metricCode) {
        CapexMetricCodes.DGS10 -> DGS10
        CapexMetricCodes.BAA10Y -> BAA10Y
        CapexMetricCodes.HY_OAS -> HY_OAS
        CapexMetricCodes.IG_OAS -> IG_OAS
        CapexMetricCodes.CRWV -> CRWV
        CapexMetricCodes.ORCL -> ORCL
        CapexMetricCodes.HYG -> HYG
        CapexMetricCodes.OBDC -> OBDC
        CapexMetricCodes.ARCC -> ARCC
        CapexMetricCodes.TOKEN_MEDIAN -> TOKEN_MEDIAN
        else -> null
    }

    val all: List<String> = listOf(
        DGS10, BAA10Y, HY_OAS, IG_OAS, CRWV, ORCL, HYG, OBDC, ARCC, TOKEN_MEDIAN,
    )
}
