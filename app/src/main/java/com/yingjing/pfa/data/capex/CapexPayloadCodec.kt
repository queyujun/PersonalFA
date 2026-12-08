package com.yingjing.pfa.data.capex

import com.yingjing.pfa.domain.model.CapexPayload
import kotlinx.serialization.json.Json

/** 快照 payload 的 JSON 编解码（Room 只存字符串；坏数据按 null 处理，不让单行坏数据拖垮页面）。 */
object CapexPayloadCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(payload: CapexPayload): String = json.encodeToString(CapexPayload.serializer(), payload)

    fun decode(text: String): CapexPayload? =
        runCatching { json.decodeFromString(CapexPayload.serializer(), text) }.getOrNull()
}
