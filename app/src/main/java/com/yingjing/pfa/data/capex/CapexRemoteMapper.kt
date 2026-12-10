package com.yingjing.pfa.data.capex

import com.yingjing.pfa.data.remote.RemoteMetric
import com.yingjing.pfa.data.remote.RemoteSnapshot
import com.yingjing.pfa.domain.model.CapexLayerNote
import com.yingjing.pfa.domain.model.CapexMetric
import com.yingjing.pfa.domain.model.CapexMetricCodes
import com.yingjing.pfa.domain.model.CapexPayload
import com.yingjing.pfa.domain.model.CapexProvenance
import java.time.Instant

/** 远端快照映射结果：有效 metric 与 layers 分开校验，互不牵连。 */
data class RemoteMapped(
    val payload: CapexPayload,
    val aiUpdatedAtMs: Long?,
    val droppedMetrics: Set<String>,
    val layersValid: Boolean,
)

/**
 * 服务端快照 → 本地 payload（纯函数）。
 *
 * 容错策略（宁可少用，不可写坏）：
 * - 未知 code / 非有限数值 / 空 unit·asOf·source 的 metric 丢弃并记入 droppedMetrics；
 * - 服务端理论上永不输出 `manual`，若出现也丢弃（manual 是本地专用语义）；
 * - layers 用与本地 AI 相同的 [CapexAiParser] 规则校验，不合法则整块丢弃（保留本地旧 layers）；
 * - `method` 一律改写为 `remote`，让 UI 能标记「云端」。
 */
object CapexRemoteMapper {

    private val requiredLayers = listOf("commercialization", "financing", "token", "power")

    fun map(remote: RemoteSnapshot): RemoteMapped {
        val dropped = mutableSetOf<String>()
        val metrics = buildMap {
            for ((code, m) in remote.metrics) {
                val converted = convert(code, m)
                if (converted == null) dropped += code else put(code, converted)
            }
        }
        val layers = convertLayers(remote)
        val payload = CapexPayload(
            asOf = remote.asOf.ifBlank { "" },
            metrics = metrics,
            layers = layers ?: emptyMap(),
            warnings = remote.warnings.filter { it.isNotBlank() },
            aiModel = remote.ai?.model,
            aiUpdatedAt = parseInstant(remote.ai?.updatedAt),
            manualUpdatedAt = null,
            remoteStatus = remote.status.takeIf { it.isNotBlank() },
        )
        return RemoteMapped(
            payload = payload,
            aiUpdatedAtMs = payload.aiUpdatedAt,
            droppedMetrics = dropped,
            layersValid = layers != null,
        )
    }

    private fun convert(code: String, m: RemoteMetric): CapexMetric? {
        if (code !in CapexMetricCodes.auto && code !in CapexMetricCodes.manual) return null
        if (!m.value.isFinite()) return null
        if (m.unit.isBlank() || m.asOf.isBlank() || m.source.isBlank()) return null
        if (m.method.equals("manual", ignoreCase = true)) return null
        return CapexMetric(
            value = m.value,
            unit = m.unit,
            asOf = m.asOf,
            source = m.source,
            method = "remote",
            note = m.note?.takeIf { it.isNotBlank() },
            confidence = m.confidence?.takeIf { it in 0.0..1.0 },
            stale = m.stale,
            provenance = m.provenance?.takeIf { it.url.startsWith("https://") }?.let {
                CapexProvenance(
                    kind = it.kind,
                    url = it.url,
                    title = it.title,
                    quote = it.quote,
                    retrievedAt = it.retrievedAt,
                )
            },
        )
    }

    /** 四层全部存在且长度在限制内才接受，否则返回 null（保留本地旧 layers）。 */
    private fun convertLayers(remote: RemoteSnapshot): Map<String, CapexLayerNote>? {
        if (remote.layers.isEmpty()) return null
        val converted = remote.layers.mapValues { (_, note) ->
            CapexLayerNote(
                summary = note.summary,
                warnings = note.warnings,
            )
        }
        if (requiredLayers.any { converted[it]?.summary.isNullOrBlank() }) return null
        if (converted.values.any { it.summary.length > CapexAiParser.MAX_LAYER_CHARS }) return null
        if (converted.values.any { it.warnings.size > CapexAiParser.MAX_WARNINGS }) return null
        return converted
    }

    private fun parseInstant(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
            .getOrNull()
    }
}
