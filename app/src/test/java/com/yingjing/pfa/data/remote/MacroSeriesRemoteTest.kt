package com.yingjing.pfa.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

class MacroSeriesRemoteTest {

    private lateinit var server: MockWebServer
    private val requests = mutableListOf<RecordedRequest>()
    private var routes: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }
    private lateinit var remote: DefaultMacroSeriesRemote

    @Before
    fun setup() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                return routes(request)
            }
        }
        server.start()
        remote = DefaultMacroSeriesRemote(OkHttpClient()).apply {
            cboeBaseUrl = server.url("/cboe/").toString()
            fredUrl = server.url("/fred").toString()
            sinaFuturesUrl = server.url("/sina").toString()
            blockchainUrl = server.url("/hash").toString()
            coinMetricsUrl = server.url("/cm").toString()
            clock = Clock.fixed(LocalDate.of(2026, 12, 3).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun path(r: RecordedRequest) = r.requestUrl!!.encodedPath

    @Test
    fun `fred signed keeps negative values`() = runBlocking {
        routes = { MockResponse().setBody("observation_date,T10Y2Y\n2026-12-01,-0.12\n2026-12-02,0.21\n") }
        val result = remote.fetchFred("T10Y2Y", since = null, allowNegative = true) as SeriesFetch.Updated
        assertEquals(listOf(-0.12, 0.21), result.points.map { it.value })
        assertEquals("T10Y2Y", requests.single().requestUrl!!.queryParameter("id"))
        assertNull(requests.single().requestUrl!!.queryParameter("cosd"))
    }

    @Test
    fun `fred positive rejects negative`() = runBlocking {
        routes = { MockResponse().setBody("observation_date,VXVCLS\n2026-12-01,-1\n2026-12-02,22.5\n") }
        val result = remote.fetchFred("VXVCLS", since = LocalDate.of(2026, 11, 1), allowNegative = false) as SeriesFetch.Updated
        assertEquals(listOf(22.5), result.points.map { it.value })
        assertEquals("2026-11-01", requests.single().requestUrl!!.queryParameter("cosd"))
    }

    @Test
    fun `cboe conditional request maps 304`() = runBlocking {
        routes = { MockResponse().setResponseCode(304) }
        assertEquals(SeriesFetch.NotModified, remote.fetchCboe("VIX3M", "LM-1"))
        assertEquals("LM-1", requests.single().getHeader("If-Modified-Since"))
        assertEquals("/cboe/VIX3M_History.csv", path(requests.single()))
    }

    @Test
    fun `sina futures request includes symbol and parses jsonp`() = runBlocking {
        routes = {
            MockResponse().setBody(
                "/*<script>location.href='//sina.com';</script>*/\n" +
                    "var _=([{\"date\":\"2026-12-01\",\"close\":\"12489.1\"},{\"date\":\"2026-12-02\",\"close\":\"12500.2\"}]);",
            )
        }
        val result = remote.fetchSinaFutures("CAD", since = LocalDate.of(2026, 11, 1)) as SeriesFetch.Updated
        assertEquals(2, result.points.size)
        assertEquals("CAD", requests.single().requestUrl!!.queryParameter("symbol"))
    }

    @Test
    fun `sina futures filters before since minus overlap`() = runBlocking {
        routes = {
            MockResponse().setBody(
                "var _=([{\"date\":\"2026-01-01\",\"close\":\"1\"},{\"date\":\"2026-12-02\",\"close\":\"2\"}]);",
            )
        }
        val result = remote.fetchSinaFutures("GC", since = LocalDate.of(2026, 11, 20)) as SeriesFetch.Updated
        assertEquals(1, result.points.size)
        assertEquals(2.0, result.points.single().value, 1e-9)
    }

    @Test
    fun `hash rate falls back to coin metrics`() = runBlocking {
        routes = { r ->
            when (path(r)) {
                "/hash" -> MockResponse().setResponseCode(503)
                "/cm" -> MockResponse().setBody(
                    """{"data":[{"time":"2026-12-02T00:00:00.000000000Z","HashRate":"1053011899.6"}]}""",
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        val result = remote.fetchHashRate(since = LocalDate.of(2026, 11, 20)) as SeriesFetch.Updated
        assertEquals(1053011899.6, result.points.single().value, 0.001)
        assertEquals(listOf("/hash", "/cm"), requests.map { path(it) })
        assertEquals("2years", requests[0].requestUrl!!.queryParameter("timespan"))
        assertEquals("2026-11-13", requests[1].requestUrl!!.queryParameter("start_time"))
    }

    @Test
    fun `first hash load requests full history`() = runBlocking {
        routes = { MockResponse().setBody("""{"values":[{"x":1793664000,"y":1032533926.3}]}""") }
        remote.fetchHashRate(since = null)
        assertEquals("all", requests.single().requestUrl!!.queryParameter("timespan"))
    }

    @Test
    fun `network failure returns failed`() = runBlocking {
        server.shutdown()
        assertEquals(SeriesFetch.Failed, remote.fetchFred("T10Y2Y", null, true))
    }

    @Test
    fun `empty parse returns failed`() = runBlocking {
        routes = { MockResponse().setBody("observation_date,NFCI\n") }
        assertEquals(SeriesFetch.Failed, remote.fetchFred("NFCI", null, true))
    }

    @Test
    fun `oversized body is rejected`() = runBlocking {
        val huge = buildString {
            append("observation_date,X\n")
            while (length < 6 * 1024 * 1024 + 100) append("2026-12-01,1.0\n")
        }
        routes = { MockResponse().setBody(huge) }
        assertEquals(SeriesFetch.Failed, remote.fetchFred("X", null, true))
    }

    @Test
    fun `vix3m fred fallback mapping`() {
        assertEquals("VXVCLS", DefaultMacroSeriesRemote.fredFallback("VIX3M"))
        assertNull(DefaultMacroSeriesRemote.fredFallback("VIX"))
    }
}
