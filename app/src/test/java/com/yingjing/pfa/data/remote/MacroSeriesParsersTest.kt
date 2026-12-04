package com.yingjing.pfa.data.remote

import com.yingjing.pfa.domain.model.SeriesPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MacroSeriesParsersTest {

    private fun day(s: String) = LocalDate.parse(s).toEpochDay()

    @Test
    fun `sina jsonp parses date and close and ignores prefix`() {
        val body = """
            /*<script>location.href='//sina.com';</script>*/
            var _=([{"date":"2016-12-05","open":"1182.6","high":"1190.2","low":"1158.6","close":"1172.1","volume":"0"},
                    {"date":"2016-12-06","open":"1175","close":"1180.5","volume":"1"}]);
        """.trimIndent()
        assertEquals(
            listOf(SeriesPoint(day("2016-12-05"), 1172.1), SeriesPoint(day("2016-12-06"), 1180.5)),
            MarketSeriesParsers.parseSinaFuturesJsonp(body),
        )
    }

    @Test
    fun `sina jsonp skips bad rows and empty bodies`() {
        val body = """var _=([{"date":"bad","close":"1172.1"},{"date":"2016-12-05","close":""},
            {"date":"2016-12-06","close":"-1"},{"date":"2016-12-07","close":"1200"}])"""
        assertEquals(listOf(SeriesPoint(day("2016-12-07"), 1200.0)), MarketSeriesParsers.parseSinaFuturesJsonp(body))
        assertTrue(MarketSeriesParsers.parseSinaFuturesJsonp("no array here").isEmpty())
        assertTrue(MarketSeriesParsers.parseSinaFuturesJsonp("[]").isEmpty())
    }

    @Test
    fun `blockchain hash json maps seconds and skips invalid`() {
        val body = """{"status":"ok","values":[
            {"x":1793664000,"y":1032533926.3},
            {"x":1793750400,"y":0},
            {"x":"bad","y":1},
            {"x":1793836800,"y":1053011899.6}
        ]}"""
        val points = MarketSeriesParsers.parseBlockchainHashJson(body)
        assertEquals(2, points.size)
        assertEquals(Math.floorDiv(1793664000L, 86_400L), points.first().epochDay)
        assertEquals(1053011899.6, points.last().value, 0.001)
    }

    @Test
    fun `coin metrics hash json parses iso time`() {
        val body = """{"data":[
            {"asset":"btc","time":"2026-11-28T00:00:00.000000000Z","HashRate":"952038159.28"},
            {"asset":"btc","time":"2026-11-29T00:00:00.000000000Z","HashRate":"0"}
        ]}"""
        assertEquals(
            listOf(SeriesPoint(day("2026-11-28"), 952038159.28)),
            MarketSeriesParsers.parseCoinMetricsHashJson(body),
        )
        assertTrue(MarketSeriesParsers.parseCoinMetricsHashJson("""{"data":null}""").isEmpty())
    }

    @Test
    fun `fred signed keeps negative and zero and skips missing`() {
        val csv = """
            observation_date,T10Y2Y
            2026-11-30,-0.12
            2026-12-01,0.00
            2026-12-02,.
            2026-12-03,
            2026-12-04,0.21
        """.trimIndent()
        assertEquals(
            listOf(
                SeriesPoint(day("2026-11-30"), -0.12),
                SeriesPoint(day("2026-12-01"), 0.0),
                SeriesPoint(day("2026-12-04"), 0.21),
            ),
            MarketSeriesParsers.parseFredCsvSigned(csv),
        )
    }

    @Test
    fun `fred positive parser still rejects negative`() {
        val csv = "observation_date,VIXCLS\n2026-11-30,-1\n2026-12-01,18.5\n"
        assertEquals(listOf(SeriesPoint(day("2026-12-01"), 18.5)), MarketSeriesParsers.parseFredCsv(csv))
    }

    @Test
    fun `dedupe keeps last value for the same day`() {
        val csv = "observation_date,BAA10Y\n2026-12-01,1.5\n2026-12-01,1.6\n"
        assertEquals(listOf(SeriesPoint(day("2026-12-01"), 1.6)), MarketSeriesParsers.parseFredCsvSigned(csv))
    }
}
