package com.yingjing.pfa.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import javax.inject.Inject

/** 云端快照的原始响应（未做业务校验）。 */
sealed interface SnapshotFetch {
    /** 200：返回原始 JSON 正文与 ETag（可能为空串）。 */
    data class Body(val json: String, val etag: String?, val schemaVersion: Int?) : SnapshotFetch

    /** 304：ETag 命中，云端没有更新的快照。 */
    data class NotModified(val etag: String?) : SnapshotFetch

    data class Failed(val failure: SnapshotFailure, val detail: String? = null) : SnapshotFetch
}

enum class SnapshotFailure {
    NOT_CONFIGURED,
    INSECURE_URL,
    NETWORK,
    TIMEOUT,
    UNAUTHORIZED,
    FORBIDDEN,
    RATE_LIMITED,
    SERVER_ERROR,
    TOO_LARGE,
    NOT_FOUND,
    BAD_PAYLOAD,
}

/**
 * 自建云端 AI 资本开支服务的只读客户端。
 *
 * 安全约束：
 * - 只接受 https://，非 https 直接拒绝（不发请求）；
 * - token 只进 `Authorization: Bearer` 头，不进 URL、不进日志；
 * - 只发 GET，不上传任何本地数据；
 * - 响应体上限 256 KB，超限按 [SnapshotFailure.TOO_LARGE] 处理。
 */
interface CapexSnapshotRemote {
    /**
     * @param serverUrl 服务基址，例如 `https://capex.example.com`
     * @param token App 访问令牌明文
     * @param etag 上次成功拉取的 ETag；为空表示全量拉取
     */
    suspend fun fetchLatest(serverUrl: String, token: String, etag: String?): SnapshotFetch
}

class DefaultCapexSnapshotRemote @Inject constructor(
    private val client: OkHttpClient,
) : CapexSnapshotRemote {

    /** 测试可改；生产为固定路径。 */
    internal var latestPath: String = "/api/capex/v1/snapshots/latest"

    /**
     * 测试专用开关：MockWebServer 只能提供明文 http，产品的 https 强制会让所有
     * 状态码/header 用例都打不通。生产构建下恒为 false。
     */
    internal var allowInsecureForTest: Boolean = false

    override suspend fun fetchLatest(
        serverUrl: String,
        token: String,
        etag: String?,
    ): SnapshotFetch = withContext(Dispatchers.IO) {
        val base = serverUrl.trim().trimEnd('/')
        if (base.isEmpty() || token.isBlank()) return@withContext SnapshotFetch.Failed(SnapshotFailure.NOT_CONFIGURED)
        if (!allowInsecureForTest && !base.startsWith("https://", ignoreCase = true)) {
            return@withContext SnapshotFetch.Failed(SnapshotFailure.INSECURE_URL)
        }
        val url = (base + latestPath).toHttpUrlOrNull()
            ?: return@withContext SnapshotFetch.Failed(SnapshotFailure.NOT_CONFIGURED)

        val builder = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        if (!etag.isNullOrBlank()) builder.header("If-None-Match", etag)

        try {
            client.newCall(builder.build()).execute().use { response -> classify(response) }
        } catch (_: SocketTimeoutException) {
            SnapshotFetch.Failed(SnapshotFailure.TIMEOUT)
        } catch (_: IOException) {
            SnapshotFetch.Failed(SnapshotFailure.NETWORK)
        }
    }

    private fun classify(response: Response): SnapshotFetch {
        val etag = response.header("ETag")
        return when (response.code) {
            304 -> SnapshotFetch.NotModified(etag)
            200 -> {
                val body = response.readBodyCapped()
                    ?: return SnapshotFetch.Failed(SnapshotFailure.TOO_LARGE)
                val version = response.header("X-Capex-Schema-Version")?.toIntOrNull()
                SnapshotFetch.Body(body, etag, version)
            }
            401 -> SnapshotFetch.Failed(SnapshotFailure.UNAUTHORIZED)
            403 -> SnapshotFetch.Failed(SnapshotFailure.FORBIDDEN)
            404 -> SnapshotFetch.Failed(SnapshotFailure.NOT_FOUND)
            429 -> SnapshotFetch.Failed(SnapshotFailure.RATE_LIMITED, response.header("Retry-After"))
            in 500..599 -> SnapshotFetch.Failed(SnapshotFailure.SERVER_ERROR, response.code.toString())
            else -> SnapshotFetch.Failed(SnapshotFailure.BAD_PAYLOAD, response.code.toString())
        }
    }

    private fun Response.readBodyCapped(): String? {
        val source = body?.source() ?: return null
        source.request(MAX_BODY_BYTES + 1)
        if (source.buffer.size > MAX_BODY_BYTES) return null
        return source.buffer.readUtf8()
    }

    private companion object {
        const val MAX_BODY_BYTES = 256L * 1024
    }
}

// ---- 线格式（与服务端 SnapshotDoc 的 camelCase 别名一一对应） ----

@Serializable
data class RemoteProvenance(
    val kind: String = "",
    val url: String = "",
    val title: String? = null,
    val quote: String? = null,
    val retrievedAt: String? = null,
)

@Serializable
data class RemoteMetric(
    val value: Double,
    val unit: String = "",
    val asOf: String = "",
    val source: String = "",
    val method: String = "auto",
    val confidence: Double? = null,
    val stale: Boolean = false,
    val note: String? = null,
    val provenance: RemoteProvenance? = null,
)

@Serializable
data class RemoteLayerNote(
    val summary: String = "",
    val warnings: List<String> = emptyList(),
)

@Serializable
data class RemoteAiInfo(
    val model: String? = null,
    val updatedAt: String? = null,
    val promptVersion: String? = null,
)

@Serializable
data class RemoteSourceStatus(
    val id: String = "",
    val ok: Boolean = true,
    val metrics: Int = 0,
    val latencyMs: Int? = null,
    val error: String? = null,
)

/** 服务端快照文档；字段与服务端 `SnapshotDoc` 保持一致（camelCase）。 */
@Serializable
data class RemoteSnapshot(
    val schemaVersion: Int = 1,
    val snapshotId: String = "",
    val asOf: String = "",
    val generatedAt: String = "",
    val status: String = "partial",
    val ai: RemoteAiInfo? = null,
    val metrics: Map<String, RemoteMetric> = emptyMap(),
    val layers: Map<String, RemoteLayerNote> = emptyMap(),
    val warnings: List<String> = emptyList(),
    val sources: List<RemoteSourceStatus> = emptyList(),
)

object RemoteSnapshotCodec {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun decode(text: String): RemoteSnapshot? =
        runCatching { json.decodeFromString(RemoteSnapshot.serializer(), text) }.getOrNull()
}
