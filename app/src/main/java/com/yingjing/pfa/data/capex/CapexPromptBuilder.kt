package com.yingjing.pfa.data.capex

import com.yingjing.pfa.data.ai.AiChatMessage
import com.yingjing.pfa.domain.model.CapexMetric
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 发给模型的公开数据（只有指标/单位/日期/来源，无持仓、身份、备注）。 */
@Serializable
private data class PromptMetric(
    val code: String,
    val label: String,
    val value: Double,
    val unit: String,
    val asOf: String,
    val source: String,
)

@Serializable
private data class PromptPayload(
    val asOf: String,
    val metrics: List<PromptMetric>,
)

/** 构造 DeepSeek 提示词：要求严格 JSON、四层固定 key、不得编造数字。 */
object CapexPromptBuilder {

    private val json = Json { encodeDefaults = true }

    private val labels = mapOf(
        "dgs10" to "US 10Y Treasury yield",
        "baa10y" to "Moody's Baa minus 10Y Treasury spread",
        "hy_oas" to "US high-yield OAS (3Y window)",
        "ig_oas" to "US investment-grade OAS (3Y window)",
        "crwv" to "CoreWeave (CRWV) last price",
        "orcl" to "Oracle (ORCL) last price",
        "hyg" to "High-yield bond ETF (HYG) last price",
        "obdc" to "Blue Owl BDC (OBDC) last price",
        "arcc" to "Ares Capital (ARCC) last price",
        "token_median" to "OpenRouter paid-model median blended price ($/1M tokens)",
        "token_models" to "OpenRouter paid model count",
        "cloud_operating_margin" to "Cloud operating margin (manual)",
        "ex_frontier_order_growth" to "Order growth excluding frontier labs (manual)",
        "coreweave_ytm" to "CoreWeave 2031 bond YTM (manual)",
        "pjm_capacity_price" to "PJM capacity auction price (manual)",
        "gev_backlog" to "GE Vernova backlog (manual)",
        "eia_monthly_additions" to "EIA monthly capacity additions (manual)",
    )

    fun messages(
        asOf: String,
        metrics: Map<String, CapexMetric>,
        localeTag: String,
    ): List<AiChatMessage> {
        val payload = PromptPayload(
            asOf = asOf,
            metrics = metrics.entries.sortedBy { it.key }.map { (code, m) ->
                PromptMetric(
                    code = code,
                    label = labels[code] ?: code,
                    value = m.value,
                    unit = m.unit,
                    asOf = m.asOf,
                    source = m.source,
                )
            },
        )
        val payloadJson = json.encodeToString(PromptPayload.serializer(), payload)
        val system = """
            You are a cautious editor for an AI-capex dashboard. You receive a JSON set of public market metrics.
            Write four layer notes: commercialization, financing, token, power.
            Rules:
            - Use ONLY the supplied numbers. Never invent, change, or extrapolate a number.
            - Manual values are intentionally not supplied. If a layer has no data, say it is pending manual input.
            - No investment advice, no price targets, no hype.
            - Output language: $localeTag.
            - Output STRICT JSON only (no Markdown), matching:
              {"summary":"one short headline","layers":{"commercialization":{"summary":"...","warnings":["..."]},"financing":{"summary":"...","warnings":[]},"token":{"summary":"...","warnings":[]},"power":{"summary":"...","warnings":[]}},"warnings":["..."]}
            - Each layer summary <= 220 Chinese characters (or similar length in other languages); max 3 warnings per layer.
        """.trimIndent()
        val user = "Public metrics as of $asOf:\n$payloadJson\nReturn the strict JSON now."
        return listOf(
            AiChatMessage(role = "system", content = system),
            AiChatMessage(role = "user", content = user),
        )
    }
}
