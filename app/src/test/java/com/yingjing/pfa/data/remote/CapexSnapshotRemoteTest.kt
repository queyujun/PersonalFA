package com.yingjing.pfa.data.remote

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Duration

/**
 * 云端快照客户端：状态码映射、ETag 条件请求、https 强制、响应上限、token 只进 header。
 *
 * MockWebServer 只提供明文 http，生产代码强制 https，所以走真实请求的用例
 * 打开 [DefaultCapexSnapshotRemote.allowInsecureForTest]；协议检查用例保持关闭。
 */
class CapexSnapshotRemoteTest {

    private lateinit var server: MockWebServer
    private lateinit var remote: DefaultCapexSnapshotRemote

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        remote = DefaultCapexSnapshotRemote(
            OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(2))
                .readTimeout(Duration.ofSeconds(2))
                .callTimeout(Duration.ofSeconds(5))
                .build(),
        )
        remote.allowInsecureForTest = true
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun base(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun nonHttpsUrlIsRejectedWithoutSendingRequest() = runTest {
        remote.allowInsecureForTest = false
        val result = remote.fetchLatest("http://insecure.example", "tok", null)
        assertEquals(SnapshotFailure.INSECURE_URL, (result as SnapshotFetch.Failed).failure)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun blankUrlOrTokenIsNotConfigured() = runTest {
        assertEquals(
            SnapshotFailure.NOT_CONFIGURED,
            (remote.fetchLatest("", "tok", null) as SnapshotFetch.Failed).failure,
        )
        assertEquals(
            SnapshotFailure.NOT_CONFIGURED,
            (remote.fetchLatest("https://x.example", "   ", null) as SnapshotFetch.Failed).failure,
        )
        assertEquals(0, server.requestCount)
    }

    @Test
    fun unauthorizedIsClassified() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(SnapshotFailure.UNAUTHORIZED, (remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed).failure)
    }

    @Test
    fun forbiddenIsClassified() = runTest {
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(SnapshotFailure.FORBIDDEN, (remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed).failure)
    }

    @Test
    fun rateLimitedCarriesRetryAfter() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
        val failed = remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed
        assertEquals(SnapshotFailure.RATE_LIMITED, failed.failure)
        assertEquals("60", failed.detail)
    }

    @Test
    fun notFoundMeansNoSnapshot() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(SnapshotFailure.NOT_FOUND, (remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed).failure)
    }

    @Test
    fun serverErrorIsClassified() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        val failed = remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed
        assertEquals(SnapshotFailure.SERVER_ERROR, failed.failure)
        assertEquals("503", failed.detail)
    }

    @Test
    fun unexpectedStatusIsBadPayload() = runTest {
        server.enqueue(MockResponse().setResponseCode(418))
        assertEquals(SnapshotFailure.BAD_PAYLOAD, (remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed).failure)
    }

    @Test
    fun notModifiedIsRecognizedAndResendsEtag() = runTest {
        server.enqueue(MockResponse().setResponseCode(304).setHeader("ETag", "\"abc\""))
        val result = remote.fetchLatest(base(), "tok", "\"abc\"")
        assertTrue(result is SnapshotFetch.NotModified)
        assertEquals("\"abc\"", (result as SnapshotFetch.NotModified).etag)
        assertEquals("\"abc\"", server.takeRequest().getHeader("If-None-Match"))
    }

    @Test
    fun bodyReturnsJsonEtagAndSchemaHeader() = runTest {
        val body = """{"schemaVersion":1,"snapshotId":"s1"}"""
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "\"v1\"")
                .setHeader("X-Capex-Schema-Version", "1")
                .setBody(body),
        )
        val result = remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Body
        assertEquals(body, result.json)
        assertEquals("\"v1\"", result.etag)
        assertEquals(1, result.schemaVersion)
    }

    @Test
    fun oversizedBodyIsRejected() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("x".repeat(300 * 1024)))
        assertEquals(SnapshotFailure.TOO_LARGE, (remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed).failure)
    }

    @Test
    fun tokenOnlyTravelsInAuthorizationHeader() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        remote.fetchLatest("${base()}/", "secret-token", null)
        val request = server.takeRequest()
        assertEquals("Bearer secret-token", request.getHeader("Authorization"))
        assertNull(request.requestUrl?.queryParameter("token"))
        assertEquals("/api/capex/v1/snapshots/latest", request.requestUrl?.encodedPath)
    }

    @Test
    fun networkFailureIsClassified() = runTest {
        server.shutdown()
        val failed = remote.fetchLatest(base(), "tok", null) as SnapshotFetch.Failed
        assertTrue(failed.failure in setOf(SnapshotFailure.NETWORK, SnapshotFailure.TIMEOUT))
    }
}
