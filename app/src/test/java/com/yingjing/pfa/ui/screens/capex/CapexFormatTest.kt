package com.yingjing.pfa.ui.screens.capex

import com.yingjing.pfa.domain.model.CapexMetric
import org.junit.Assert.assertEquals
import org.junit.Test

class CapexFormatTest {

    @Test
    fun formatsUnitsWithoutMixingPercentAndDollar() {
        assertEquals("5.07%", formatCapexValue(5.07, "%"))
        assertEquals("$52.68", formatCapexValue(52.68, "$"))
        assertEquals("$3.92/1M", formatCapexValue(3.92, "$/1M"))
        assertEquals("$325", formatCapexValue(325.0, "$/MW-day"))
        assertEquals("12.3B", formatCapexValue(12.3, "\$B"))
        assertEquals("2.4 GW", formatCapexValue(2.4, "GW"))
        assertEquals("468", formatCapexValue(468.0, "个"))
    }

    @Test
    fun nullMetricShowsDash() {
        assertEquals("—", formatCapexMetric(null))
        assertEquals("5.07%", formatCapexMetric(CapexMetric(5.07, "%", "2026-12-02", "FRED", "auto")))
    }
}
