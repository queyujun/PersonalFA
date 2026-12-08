package com.yingjing.pfa.data.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** OpenRouter 模型价格快照：付费模型的中位混合价（$/1M tokens）与模型数。 */
data class OpenRouterPricing(
    val medianBlendedPerMillion: Double,
    val paidModels: Int,
)

/**
 * AI 资本开支专用解析器（纯函数）。
 *
 * OpenRouter `/api/v1/models`：`data[].pricing.prompt` / `completion` 为**每 token 美元**字符串。
 * 只统计 prompt 与 completion 均 > 0 的付费模型；混合价 = (prompt + completion) × 1e6 / 2。
 */
object CapexParsers {

    private val json = Json { ignoreUnknownKeys = true }

    fun parseOpenRouterPricing(body: String): OpenRouterPricing? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val data = root["data"] as? JsonArray ?: return null
        val blended = data.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val pricing = obj["pricing"] as? JsonObject ?: return@mapNotNull null
            val prompt = pricing.stringDouble("prompt") ?: return@mapNotNull null
            val completion = pricing.stringDouble("completion") ?: return@mapNotNull null
            if (!prompt.isFinite() || !completion.isFinite()) return@mapNotNull null
            if (prompt <= 0.0 || completion <= 0.0) return@mapNotNull null
            (prompt + completion) * 1_000_000.0 / 2.0
        }.sorted()
        if (blended.isEmpty()) return null
        val mid = blended.size / 2
        val median = if (blended.size % 2 == 0) (blended[mid - 1] + blended[mid]) / 2.0 else blended[mid]
        return OpenRouterPricing(medianBlendedPerMillion = median, paidModels = blended.size)
    }

    private fun JsonObject.stringDouble(key: String): Double? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
}
