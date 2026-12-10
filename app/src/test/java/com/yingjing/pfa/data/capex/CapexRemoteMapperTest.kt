package com.yingjing.pfa.data.capex

import com.yingjing.pfa.data.remote.RemoteAiInfo
import com.yingjing.pfa.data.remote.RemoteLayerNote
import com.yingjing.pfa.data.remote.RemoteMetric
import com.yingjing.pfa.data.remote.RemoteProvenance
import com.yingjing.pfa.data.remote.RemoteSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 远端 DTO → 本地 payload：未知 code、非法数值、manual、layers 容错。 */
class CapexRemoteMapperTest {

    private fun metric(
        value: Double = 5.07,
        unit: String = "%",
        asOf: String = "2026-12-05",
        source: String = "FRED DGS10",
        method: String = "auto",
        provenanceUrl: String? = "https://fred.stlouisfed.org/series/DGS10",
    ) = RemoteMetric(
        value = value,
        unit = unit,
        asOf = asOf,
        source = source,
        method = method,
        provenance = provenanceUrl?.let {
            RemoteProvenance(kind = "official", url = it, retrievedAt = "2026-12-08T07:01:44+08:00")
        },
    )

    private fun layers() = mapOf(
        "commercialization" to RemoteLayerNote("云利润率 32%"),
        "financing" to RemoteLayerNote("HY OAS 走阔"),
        "token" to RemoteLayerNote("中位价下行"),
        "power" to RemoteLayerNote("PJM 容量价企稳"),
    )

    @Test
    fun mapsKnownMetricAndRewritesMethodToRemote() {
        val remote = RemoteSnapshot(
            asOf = "2026-12-05",
            metrics = mapOf("dgs10" to metric()),
            layers = layers(),
            ai = RemoteAiInfo(model = "deepseek-chat", updatedAt = "2026-12-08T07:02:03+08:00"),
            warnings = listOf("coreweave_ytm is 10 days old"),
        )
        val mapped = CapexRemoteMapper.map(remote)
        val dgs = mapped.payload.metrics.getValue("dgs10")
        assertEquals(5.07, dgs.value, 1e-9)
        assertEquals("remote", dgs.method)
        assertEquals("https://fred.stlouisfed.org/series/DGS10", dgs.provenance?.url)
        assertEquals("deepseek-chat", mapped.payload.aiModel)
        assertTrue(mapped.payload.aiUpdatedAt!! > 0)
        assertEquals(listOf("coreweave_ytm is 10 days old"), mapped.payload.warnings)
        assertTrue(mapped.layersValid)
        assertEquals(emptySet<String>(), mapped.droppedMetrics)
    }

    @Test
    fun unknownCodeIsDropped() {
        val remote = RemoteSnapshot(metrics = mapOf("not_a_real_code" to metric()), layers = layers())
        val mapped = CapexRemoteMapper.map(remote)
        assertTrue(mapped.payload.metrics.isEmpty())
        assertEquals(setOf("not_a_real_code"), mapped.droppedMetrics)
    }

    @Test
    fun nonFiniteValueIsDropped() {
        val remote = RemoteSnapshot(
            metrics = mapOf(
                "dgs10" to metric(value = Double.NaN),
                "baa10y" to metric(value = Double.POSITIVE_INFINITY),
            ),
            layers = layers(),
        )
        val mapped = CapexRemoteMapper.map(remote)
        assertTrue(mapped.payload.metrics.isEmpty())
        assertEquals(setOf("dgs10", "baa10y"), mapped.droppedMetrics)
    }

    @Test
    fun blankRequiredFieldsAreDropped() {
        val remote = RemoteSnapshot(
            metrics = mapOf(
                "dgs10" to metric(unit = ""),
                "baa10y" to metric(asOf = ""),
                "hy_oas" to metric(source = " "),
            ),
            layers = layers(),
        )
        val mapped = CapexRemoteMapper.map(remote)
        assertTrue(mapped.payload.metrics.isEmpty())
        assertEquals(setOf("dgs10", "baa10y", "hy_oas"), mapped.droppedMetrics)
    }

    @Test
    fun manualMethodFromServerIsRejected() {
        // 服务端本不该发 manual；万一发了也不接受（manual 是本地专用语义）。
        val remote = RemoteSnapshot(
            metrics = mapOf("coreweave_ytm" to metric(method = "manual")),
            layers = layers(),
        )
        val mapped = CapexRemoteMapper.map(remote)
        assertTrue(mapped.payload.metrics.isEmpty())
        assertEquals(setOf("coreweave_ytm"), mapped.droppedMetrics)
    }

    @Test
    fun nonHttpsProvenanceIsDroppedButMetricKept() {
        val remote = RemoteSnapshot(
            metrics = mapOf("dgs10" to metric(provenanceUrl = "http://insecure.example")),
            layers = layers(),
        )
        val mapped = CapexRemoteMapper.map(remote)
        assertNull(mapped.payload.metrics.getValue("dgs10").provenance)
    }

    @Test
    fun confidenceOutsideUnitRangeIsDropped() {
        val m = RemoteMetric(value = 1.0, unit = "%", asOf = "2026-12-05", source = "x", confidence = 1.4)
        val mapped = CapexRemoteMapper.map(RemoteSnapshot(metrics = mapOf("dgs10" to m), layers = layers()))
        assertNull(mapped.payload.metrics.getValue("dgs10").confidence)
    }

    @Test
    fun incompleteLayersAreRejectedWholesale() {
        val remote = RemoteSnapshot(
            metrics = mapOf("dgs10" to metric()),
            layers = mapOf("financing" to RemoteLayerNote("只有一层")),
        )
        val mapped = CapexRemoteMapper.map(remote)
        assertTrue(mapped.payload.layers.isEmpty())
        assertTrue(!mapped.layersValid)
        // metric 仍独立保留：layers 与 metrics 分开校验。
        assertEquals(1, mapped.payload.metrics.size)
    }

    @Test
    fun overlongLayerSummaryRejectsLayers() {
        val long = "x".repeat(CapexAiParser.MAX_LAYER_CHARS + 1)
        val remote = RemoteSnapshot(
            metrics = emptyMap(),
            layers = layers() + ("financing" to RemoteLayerNote(long)),
        )
        val mapped = CapexRemoteMapper.map(remote)
        assertTrue(mapped.payload.layers.isEmpty())
        assertTrue(!mapped.layersValid)
    }

    @Test
    fun tooManyWarningsRejectsLayers() {
        val many = List(CapexAiParser.MAX_WARNINGS + 1) { "w$it" }
        val remote = RemoteSnapshot(
            metrics = emptyMap(),
            layers = layers() + ("power" to RemoteLayerNote("ok", many)),
        )
        assertTrue(!CapexRemoteMapper.map(remote).layersValid)
    }

    @Test
    fun blankAsOfFallsBackToEmptyString() {
        val mapped = CapexRemoteMapper.map(RemoteSnapshot(metrics = emptyMap(), layers = emptyMap()))
        assertEquals("", mapped.payload.asOf)
        assertNull(mapped.payload.aiUpdatedAt)
    }

    @Test
    fun carriesRemoteStatusForInAppAlerting() {
        val partial = CapexRemoteMapper.map(
            RemoteSnapshot(status = "partial", metrics = mapOf("dgs10" to metric()), layers = layers()),
        )
        assertEquals("partial", partial.payload.remoteStatus)

        val failed = CapexRemoteMapper.map(RemoteSnapshot(status = "failed", layers = layers()))
        assertEquals("failed", failed.payload.remoteStatus)

        // 空 status 不写入，避免出现 "" 让 UI 误判
        val blank = CapexRemoteMapper.map(RemoteSnapshot(status = " ", layers = layers()))
        assertNull(blank.payload.remoteStatus)
    }
}
