package com.yingjing.pfa.data.remote

import com.yingjing.pfa.domain.model.SeriesPoint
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

/**
 * 市场状态仪表盘的宏观数据源（公开 GET，无用户数据）。
 *
 * | 序列 | 源 | 增量方式 |
 * |---|---|---|
 * | 期限利差 / Baa−10Y / NFCI | FRED CSV | `cosd` 起始日 |
 * | VIX3M | CBOE CSV（备源 FRED `VXVCLS`） | 条件请求 / `cosd` |
 * | 铜 / 金 / 大豆 / 玉米 / 小麦 | 新浪国际期货日 K（JSONP） | 无参数，按起始日本地过滤 |
 * | BTC 哈希率 | blockchain.info（备源 Coin Metrics community） | `timespan` / `start_time` |
 */
interface MacroSeriesRemote {
    suspend fun fetchFred(id: String, since: LocalDate?, allowNegative: Boolean): SeriesFetch
    suspend fun fetchCboe(code: String, ifModifiedSince: String?): SeriesFetch
    suspend fun fetchSinaFutures(symbol: String, since: LocalDate?): SeriesFetch
    suspend fun fetchHashRate(since: LocalDate?): SeriesFetch
}

class DefaultMacroSeriesRemote @Inject constructor(
    private val client: OkHttpClient,
) : MacroSeriesRemote {

    var cboeBaseUrl: String = "https://cdn.cboe.com/api/global/us_indices/daily_prices/"
    var fredUrl: String = "https://fred.stlouisfed.org/graph/fredgraph.csv"
    var sinaFuturesUrl: String =
        "https://stock.finance.sina.com.cn/futures/api/jsonp.php/var%20_=/GlobalFuturesService.getGlobalFuturesDailyKLine"
    var blockchainUrl: String = "https://api.blockchain.info/charts/hash-rate"
    var coinMetricsUrl: String = "https://community-api.coinmetrics.io/v4/timeseries/asset-metrics"

    var clock: Clock = Clock.systemDefaultZone()

    override suspend fun fetchFred(id: String, since: LocalDate?, allowNegative: Boolean): SeriesFetch {
        val builder = fredUrl.toHttpUrl().newBuilder().addQueryParameter("id", id)
        since?.let { builder.addQueryParameter("cosd", it.toString()) }
        return execute(Request.Builder().url(builder.build()).header("Accept", "text/csv").build()) { response ->
            val body = response.readBodyCapped() ?: return@execute SeriesFetch.Failed
            val points = if (allowNegative) {
                MarketSeriesParsers.parseFredCsvSigned(body)
            } else {
                MarketSeriesParsers.parseFredCsv(body)
            }
            points.toFetch()
        }
    }

    override suspend fun fetchCboe(code: String, ifModifiedSince: String?): SeriesFetch {
        val builder = Request.Builder().url("$cboeBaseUrl${code}_History.csv").header("Accept", "text/csv")
        ifModifiedSince?.let { builder.header("If-Modified-Since", it) }
        return execute(builder.build()) { response ->
            if (response.code == HTTP_NOT_MODIFIED) return@execute SeriesFetch.NotModified
            val body = response.readBodyCapped() ?: return@execute SeriesFetch.Failed
            MarketSeriesParsers.parseCboeCsv(body)
                .toFetch(replaceAll = true, lastModified = response.header("Last-Modified"))
        }
    }

    override suspend fun fetchSinaFutures(symbol: String, since: LocalDate?): SeriesFetch {
        val url = "$sinaFuturesUrl?symbol=$symbol"
        return execute(Request.Builder().url(url).header("Accept", "application/json").build()) { response ->
            val body = response.readBodyCapped() ?: return@execute SeriesFetch.Failed
            val points = MarketSeriesParsers.parseSinaFuturesJsonp(body)
            val filtered = since?.let { cut ->
                val from = cut.minusDays(OVERLAP_DAYS).toEpochDay()
                points.filter { it.epochDay >= from }
            } ?: points
            filtered.toFetch()
        }
    }

    override suspend fun fetchHashRate(since: LocalDate?): SeriesFetch {
        val url = blockchainUrl.toHttpUrl().newBuilder()
            .addQueryParameter("timespan", if (since == null) "all" else "2years")
            .addQueryParameter("format", "json")
            .addQueryParameter("sampled", "false")
            .build()
        val primary = execute(Request.Builder().url(url).header("Accept", "application/json").build()) { response ->
            val body = response.readBodyCapped() ?: return@execute SeriesFetch.Failed
            MarketSeriesParsers.parseBlockchainHashJson(body).toFetch()
        }
        if (primary != SeriesFetch.Failed) return primary
        return fetchCoinMetrics(since)
    }

    private suspend fun fetchCoinMetrics(since: LocalDate?): SeriesFetch {
        val start = since?.minusDays(OVERLAP_DAYS) ?: LocalDate.of(2009, 1, 1)
        val url = coinMetricsUrl.toHttpUrl().newBuilder()
            .addQueryParameter("assets", "btc")
            .addQueryParameter("metrics", "HashRate")
            .addQueryParameter("frequency", "1d")
            .addQueryParameter("start_time", start.toString())
            .addQueryParameter("page_size", "10000")
            .build()
        return execute(Request.Builder().url(url).header("Accept", "application/json").build()) { response ->
            val body = response.readBodyCapped() ?: return@execute SeriesFetch.Failed
            MarketSeriesParsers.parseCoinMetricsHashJson(body).toFetch()
        }
    }

    private suspend fun execute(request: Request, handle: (Response) -> SeriesFetch): SeriesFetch =
        withContext(Dispatchers.IO) {
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful && response.code != HTTP_NOT_MODIFIED) SeriesFetch.Failed
                    else handle(response)
                }
            } catch (_: IOException) {
                SeriesFetch.Failed
            }
        }

    private fun Response.readBodyCapped(): String? {
        val source = body?.source() ?: return null
        source.request(MAX_BODY_BYTES + 1)
        if (source.buffer.size > MAX_BODY_BYTES) return null
        return source.buffer.readUtf8()
    }

    private fun List<SeriesPoint>.toFetch(replaceAll: Boolean = false, lastModified: String? = null): SeriesFetch =
        if (isEmpty()) SeriesFetch.Failed else SeriesFetch.Updated(this, replaceAll, lastModified)

    private fun today(): LocalDate = LocalDate.now(clock)

    companion object {
        private const val HTTP_NOT_MODIFIED = 304
        private const val OVERLAP_DAYS = 7L
        private const val MAX_BODY_BYTES = 6L * 1024 * 1024

        /** CBOE 代码 → FRED 备源序列。 */
        internal fun fredFallback(code: String): String? = when (code) {
            "VIX3M" -> "VXVCLS"
            else -> null
        }
    }
}
