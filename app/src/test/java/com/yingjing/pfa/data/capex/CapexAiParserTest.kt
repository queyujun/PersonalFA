package com.yingjing.pfa.data.capex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CapexAiParserTest {

    private fun valid(summary: String = "融资偏紧，信用未慌") = """
        {
          "summary": "四层观察",
          "layers": {
            "commercialization": {"summary": "$summary", "warnings": []},
            "financing": {"summary": "10Y 在 5% 上方", "warnings": ["关注长端"]},
            "token": {"summary": "Token 价格仍在下行", "warnings": []},
            "power": {"summary": "待录入", "warnings": []}
          },
          "warnings": ["PJM 待更新"]
        }
    """.trimIndent()

    @Test
    fun parse_acceptsStrictJsonAndFencedJson() {
        assertNotNull(CapexAiParser.parse(valid()))
        assertNotNull(CapexAiParser.parse("```json\n${valid()}\n```"))
        assertNotNull(CapexAiParser.parse("这是判读：\n${valid()}\n以上。"))
    }

    @Test
    fun parse_rejectsMissingLayerOrInvalidJson() {
        assertNull(CapexAiParser.parse("{}"))
        assertNull(CapexAiParser.parse("not json"))
        assertNull(
            CapexAiParser.parse(
                """{"layers":{"commercialization":{"summary":"x"},"financing":{"summary":"x"},"token":{"summary":"x"}}}""",
            ),
        )
    }

    @Test
    fun parse_rejectsOverlongSummary() {
        assertNull(CapexAiParser.parse(valid("长".repeat(CapexAiParser.MAX_LAYER_CHARS + 1))))
        assertEquals(4, CapexAiParser.parse(valid())?.layers?.size)
    }
}
