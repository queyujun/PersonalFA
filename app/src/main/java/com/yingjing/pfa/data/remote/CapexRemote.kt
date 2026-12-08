package com.yingjing.pfa.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

/** AI 资本开支自动源：腾讯美股日 K + OpenRouter 模型定价（均为公开 GET）。 */
interface CapexRemote {
    suspend fun fetchTencent(code: String, since: LocalDate): SeriesFetch
    suspend fun fetchOpenRouterPricing(): OpenRouterPricing?
}

class DefaultCapexRemote @Inject constructor(
    private val client: OkHttpClient,
) : CapexRemote {

    var tencentUrl: String = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get"
    var openRouterUrl: String = "https://openrouter.ai/api/v1/models"
    var clock: Clock = Clock.systemDefaultZone()

    override suspend fun fetchTencent(code: String, since: LocalDate): SeriesFetch {
        val count = (today().toEpochDay() - since.toEpochDay() + 10).coerceIn(10, TENCENT_MAX_ROWS)
        val url = tencentUrl.toHttpUrl().newBuilder()
            .addQueryParameter("param", "$code,day,$since,,$count,qfq")
            .build()
        return execute(Request.Builder().url(url).header("Accept", "application/json").build()) { response ->
            val body = response.readBodyCapped() ?: return@execute SeriesFetch.Failed
            MarketSeriesParsers.parseTencentKline(body, code)
                .takeIf { it.isNotEmpty() }
                ?.let { SeriesFetch.Updated(it) }
                ?: SeriesFetch.Failed
        } ?: SeriesFetch.Failed
    }

    override suspend fun fetchOpenRouterPricing(): OpenRouterPricing? {
        val request = Request.Builder().url(openRouterUrl).header("Accept", "application/json").build()
        return execute(request) { response ->
            response.readBodyCapped()?.let(CapexParsers::parseOpenRouterPricing)
        }
    }

    private suspend fun <T> execute(request: Request, handle: (Response) -> T): T? =
        withContext(Dispatchers.IO) {
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else handle(response)
                }
            } catch (_: IOException) {
                null
            }
        }

    private fun Response.readBodyCapped(): String? {
        val source = body?.source() ?: return null
        source.request(MAX_BODY_BYTES + 1)
        if (source.buffer.size > MAX_BODY_BYTES) return null
        return source.buffer.readUtf8()
    }

    private fun today(): LocalDate = LocalDate.now(clock)

    private companion object {
        const val TENCENT_MAX_ROWS = 2_000L
        const val MAX_BODY_BYTES = 8L * 1024 * 1024
    }
}
