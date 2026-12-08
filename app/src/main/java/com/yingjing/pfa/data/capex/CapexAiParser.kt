package com.yingjing.pfa.data.capex

import com.yingjing.pfa.domain.model.CapexLayerNote
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** DeepSeek 只负责写四层判读；数值由应用计算，模型不得改写。 */
@Serializable
data class CapexAiResponse(
    val summary: String? = null,
    val layers: Map<String, CapexLayerNote> = emptyMap(),
    val warnings: List<String> = emptyList(),
)

/**
 * 解析并校验 AI 返回的严格 JSON。
 *
 * 校验不通过返回 null（本次更新失败、不写库），包括：
 * - 四层 key 缺失或 summary 为空；
 * - 单层 summary 超过 [MAX_LAYER_CHARS]；
 * - warnings 超过 [MAX_WARNINGS] 条或单条过长；
 * - 模型输出夹带 Markdown 代码围栏时先剥离再解析。
 */
object CapexAiParser {
    const val MAX_LAYER_CHARS = 600
    const val MAX_WARNINGS = 8
    private const val MAX_WARNING_CHARS = 240

    private val requiredLayers = listOf("commercialization", "financing", "token", "power")
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): CapexAiResponse? {
        val cleaned = extractJsonObject(text) ?: return null
        val parsed = runCatching { json.decodeFromString(CapexAiResponse.serializer(), cleaned) }.getOrNull()
            ?: return null
        if (requiredLayers.any { parsed.layers[it]?.summary.isNullOrBlank() }) return null
        if (parsed.layers.values.any { it.summary.length > MAX_LAYER_CHARS }) return null
        if (parsed.warnings.size > MAX_WARNINGS) return null
        if (parsed.warnings.any { it.length > MAX_WARNING_CHARS }) return null
        return parsed
    }

    /** 只取第一个 `{` 到最后一个 `}`，容忍模型输出 ```json 围栏或前后解释性文字。 */
    internal fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }
}
