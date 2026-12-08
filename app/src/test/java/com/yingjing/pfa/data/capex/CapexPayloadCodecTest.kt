package com.yingjing.pfa.data.capex

import com.yingjing.pfa.domain.model.CapexLayerNote
import com.yingjing.pfa.domain.model.CapexMetric
import com.yingjing.pfa.domain.model.CapexPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapexPayloadCodecTest {

    @Test
    fun roundTrip_preservesMetricsAndLayers() {
        val payload = CapexPayload(
            asOf = "2026-12-07",
            metrics = mapOf(
                "dgs10" to CapexMetric(5.07, "%", "2026-12-02", "FRED DGS10", "auto"),
                "coreweave_ytm" to CapexMetric(15.8, "%", "2026-10-15", "手动录入", "manual"),
            ),
            layers = mapOf("financing" to CapexLayerNote("10Y 在 5% 上方", listOf("关注长端"))),
            warnings = listOf("PJM 待更新"),
            aiModel = "deepseek-chat",
            aiUpdatedAt = 1_797_000_000_000,
            manualUpdatedAt = 1_796_000_000_000,
        )
        val decoded = CapexPayloadCodec.decode(CapexPayloadCodec.encode(payload))
        assertEquals(payload, decoded)
    }

    @Test
    fun decode_badJsonReturnsNull() {
        assertNull(CapexPayloadCodec.decode("not json"))
    }
}
