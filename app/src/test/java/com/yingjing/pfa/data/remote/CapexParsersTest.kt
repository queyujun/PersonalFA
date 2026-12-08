package com.yingjing.pfa.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapexParsersTest {

    @Test
    fun parseOpenRouter_usesPaidModelsMedianBlendedPrice() {
        val body = """
            {"data":[
              {"id":"a","pricing":{"prompt":"0.000001","completion":"0.000002"}},
              {"id":"b","pricing":{"prompt":"0.000002","completion":"0.000004"}},
              {"id":"free","pricing":{"prompt":"0","completion":"0"}}
            ]}
        """.trimIndent()
        val result = CapexParsers.parseOpenRouterPricing(body)
        assertEquals(2, result?.paidModels)
        assertEquals(2.25, result?.medianBlendedPerMillion ?: 0.0, 0.0001)
    }

    @Test
    fun parseOpenRouter_returnsNullWhenNoPaidModelsOrBadJson() {
        assertNull(CapexParsers.parseOpenRouterPricing("""{"data":[{"pricing":{"prompt":"0","completion":"0"}}]}"""))
        assertNull(CapexParsers.parseOpenRouterPricing("not json"))
        assertNull(CapexParsers.parseOpenRouterPricing("{}"))
    }
}
