package com.yingjing.pfa.data.repository

import androidx.room.withTransaction
import com.yingjing.pfa.data.ai.AiChatRequest
import com.yingjing.pfa.data.ai.AiRemote
import com.yingjing.pfa.data.ai.AiSettingsStore
import com.yingjing.pfa.data.capex.CapexAiParser
import com.yingjing.pfa.data.capex.CapexPayloadCodec
import com.yingjing.pfa.data.capex.CapexPromptBuilder
import com.yingjing.pfa.data.capex.CapexRemoteMapper
import com.yingjing.pfa.data.capex.CapexSettingsStore
import com.yingjing.pfa.data.local.AppDatabase
import com.yingjing.pfa.data.local.CapexSnapshotDao
import com.yingjing.pfa.data.local.CapexSnapshotEntity
import com.yingjing.pfa.data.local.MarketSeriesDao
import com.yingjing.pfa.data.local.MarketSeriesPointEntity
import com.yingjing.pfa.data.remote.CapexRemote
import com.yingjing.pfa.data.remote.CapexSnapshotRemote
import com.yingjing.pfa.data.remote.MacroSeriesRemote
import com.yingjing.pfa.data.remote.RemoteSnapshotCodec
import com.yingjing.pfa.data.remote.SeriesFetch
import com.yingjing.pfa.data.remote.SnapshotFailure
import com.yingjing.pfa.data.remote.SnapshotFetch
import com.yingjing.pfa.domain.ai.AiChatResult
import com.yingjing.pfa.domain.model.CapexLayerNote
import com.yingjing.pfa.domain.model.CapexMethod
import com.yingjing.pfa.domain.model.CapexMetric
import com.yingjing.pfa.domain.model.CapexMetricCodes
import com.yingjing.pfa.domain.model.CapexPayload
import com.yingjing.pfa.domain.model.CapexSeriesCodes
import com.yingjing.pfa.domain.model.CapexSnapshot
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.CapexFailure
import com.yingjing.pfa.domain.repository.CapexRefreshOutcome
import com.yingjing.pfa.domain.repository.CapexRefreshResult
import com.yingjing.pfa.domain.repository.CapexRepository
import com.yingjing.pfa.domain.repository.CapexSyncResult
import com.yingjing.pfa.domain.repository.CapexUpdateResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CapexRepositoryImpl @Inject constructor(
    private val macroRemote: MacroSeriesRemote,
    private val capexRemote: CapexRemote,
    private val marketSeriesDao: MarketSeriesDao,
    private val snapshotDao: CapexSnapshotDao,
    private val database: AppDatabase,
    private val aiRemote: AiRemote,
    private val settingsStore: AiSettingsStore,
    private val snapshotRemote: CapexSnapshotRemote,
    private val syncStore: CapexSettingsStore,
) : CapexRepository {

    private val lock = Mutex()
    private var pending: PendingUpdate? = null

    /** 测试可固定「今天」；生产为 null。 */
    internal var nowMsOverride: Long? = null

    override fun observeLatest(): Flow<CapexSnapshot?> =
        snapshotDao.observeLatest()
            .map { rows -> rows.firstOrNull()?.toDomain() }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()

    override fun observeSeries(codes: List<String>, fromDay: Long?): Flow<Map<String, List<SeriesPoint>>> =
        (if (fromDay == null) marketSeriesDao.observeSeries(codes) else marketSeriesDao.observeSeriesSince(codes, fromDay))
            .map { rows -> rows.groupBy({ it.seriesCode }, { SeriesPoint(it.epochDay, it.value) }) }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()

    override suspend fun refreshAuto(force: Boolean): CapexRefreshResult = lock.withLock {
        val bundle = fetchBundle()
        if (bundle.metrics.isEmpty()) {
            return CapexRefreshResult(CapexRefreshOutcome.FAILED, bundle.failed)
        }
        val previous = latestPayload()
        val payload = mergePayload(
            previous = previous,
            autoMetrics = bundle.metrics,
            layers = previous?.layers.orEmpty(),
            warnings = previous?.warnings.orEmpty(),
            aiModel = previous?.aiModel,
            aiUpdatedAt = previous?.aiUpdatedAt,
        )
        val entity = buildEntity(CapexMethod.AUTO, payload)
        val id = commit(bundle.rows, entity)
        val snapshot = entity.copy(id = id).toDomain()
            ?: return CapexRefreshResult(CapexRefreshOutcome.FAILED, bundle.failed)
        val outcome = if (bundle.failed.isEmpty()) CapexRefreshOutcome.REFRESHED else CapexRefreshOutcome.PARTIAL
        CapexRefreshResult(outcome, bundle.failed, snapshot)
    }

    override suspend fun updateWithAi(preview: Boolean): CapexUpdateResult = lock.withLock {
        val s = settingsStore.settings.first()
        if (!s.isConfigured) return CapexUpdateResult.Failed(CapexFailure.NOT_CONFIGURED)
        if (!s.consented) return CapexUpdateResult.Failed(CapexFailure.NO_CONSENT)
        val apiKey = settingsStore.apiKey() ?: return CapexUpdateResult.Failed(CapexFailure.NO_KEY)

        val bundle = fetchBundle()
        if (bundle.failed.isNotEmpty()) {
            return CapexUpdateResult.Failed(
                CapexFailure.SOURCE_FAILED,
                failedCodes = bundle.failed,
            )
        }
        val previous = latestPayload()
        val metrics = mergeManual(previous, bundle.metrics)
        val asOf = today().toString()
        // 只把自动行情发给模型；手动录入值仅本地保留（设计口径：不发送手动数据）。
        val promptMetrics = bundle.metrics
        val request = AiChatRequest(
            baseUrl = s.baseUrl,
            apiKey = apiKey,
            model = s.model,
            messages = CapexPromptBuilder.messages(asOf, promptMetrics, Locale.getDefault().toLanguageTag()),
            protocol = s.protocol,
            maxTokens = 2048,
            temperature = 0.0,
        )
        val ai = when (val result = aiRemote.complete(request)) {
            is AiChatResult.Success -> {
                val parsed = CapexAiParser.parse(result.text)
                    ?: return CapexUpdateResult.Failed(CapexFailure.AI_INVALID)
                AiOk(parsed.layers, parsed.summary, parsed.warnings, result.model ?: s.model)
            }
            is AiChatResult.Failure -> return CapexUpdateResult.Failed(
                CapexFailure.AI_FAILED,
                detail = result.detail ?: result.kind.name,
            )
        }
        val payload = CapexPayload(
            asOf = asOf,
            metrics = metrics,
            layers = ai.layers,
            warnings = ai.warnings,
            aiModel = ai.model,
            aiUpdatedAt = nowMs(),
            manualUpdatedAt = previous?.manualUpdatedAt,
        )
        val entity = buildEntity(CapexMethod.AI, payload)
        val candidate = entity.copy(id = 0).toDomain()
            ?: return CapexUpdateResult.Failed(CapexFailure.AI_INVALID)

        if (preview) {
            val token = UUID.randomUUID().toString()
            pending = PendingUpdate(token, bundle.rows, entity)
            return CapexUpdateResult.Preview(candidate, token)
        }
        val id = commit(bundle.rows, entity)
        CapexUpdateResult.Applied(candidate.copy(id = id))
    }

    override suspend fun applyPending(token: String): CapexUpdateResult = lock.withLock {
        val p = pending
        if (p == null || p.token != token) {
            return CapexUpdateResult.Failed(CapexFailure.PENDING_MISMATCH)
        }
        return try {
            val id = commit(p.rows, p.entity)
            pending = null
            val snapshot = p.entity.copy(id = id).toDomain()
                ?: return CapexUpdateResult.Failed(CapexFailure.DB_ERROR)
            CapexUpdateResult.Applied(snapshot)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            CapexUpdateResult.Failed(CapexFailure.DB_ERROR, detail = e.javaClass.simpleName)
        }
    }

    override suspend fun discardPending() {
        lock.withLock { pending = null }
    }

    override suspend fun saveManual(values: Map<String, Double?>): CapexUpdateResult = lock.withLock {
        val cleaned = values.filterKeys { it in CapexMetricCodes.manual }
        if (cleaned.isEmpty()) return CapexUpdateResult.Failed(CapexFailure.NO_DATA)
        if (cleaned.values.any { it != null && !it.isFinite() }) {
            return CapexUpdateResult.Failed(CapexFailure.NO_DATA)
        }

        val previous = latestPayload()
        val metrics = previous?.metrics.orEmpty().toMutableMap()
        cleaned.forEach { (code, value) ->
            if (value == null) {
                // 清除：只清手动来源的值，云端/自动值不归这里管。
                if (metrics[code]?.method == MANUAL_METHOD) metrics.remove(code)
            } else {
                metrics[code] = CapexMetric(
                    value = value,
                    unit = manualUnit(code),
                    asOf = today().toString(),
                    source = "手动录入",
                    method = MANUAL_METHOD,
                )
            }
        }
        val payload = CapexPayload(
            asOf = today().toString(),
            metrics = metrics,
            layers = previous?.layers.orEmpty(),
            warnings = previous?.warnings.orEmpty(),
            aiModel = previous?.aiModel,
            aiUpdatedAt = previous?.aiUpdatedAt,
            manualUpdatedAt = nowMs(),
        )
        val entity = buildEntity(CapexMethod.MANUAL, payload)
        val id = commit(emptyList(), entity)
        val snapshot = entity.copy(id = id).toDomain()
            ?: return CapexUpdateResult.Failed(CapexFailure.DB_ERROR)
        CapexUpdateResult.Applied(snapshot)
    }

    override suspend fun undoLatest(snapshotId: Long): Boolean = lock.withLock {
        val latest = snapshotDao.latest() ?: return false
        if (latest.id != snapshotId) return false
        val deleted = snapshotDao.deleteById(snapshotId) > 0
        // 撤销后必须清 watermark/ETag，否则那份远端快照永远拉不回来。
        if (deleted) syncStore.clearRemoteWatermark()
        deleted
    }

    // ---- 云端同步 ----

    override suspend fun pullRemote(): CapexSyncResult = lock.withLock {
        val sync = syncStore.syncState.first()
        val serverUrl = sync.serverUrl.trim()
        if (serverUrl.isBlank()) return CapexSyncResult.Failed(CapexFailure.REMOTE_NOT_CONFIGURED)
        if (!serverUrl.startsWith("https://", ignoreCase = true)) {
            return CapexSyncResult.Failed(CapexFailure.REMOTE_INSECURE_URL)
        }
        val token = syncStore.syncToken()
        if (token.isNullOrBlank()) return CapexSyncResult.Failed(CapexFailure.REMOTE_NOT_CONFIGURED)

        val fetch = snapshotRemote.fetchLatest(serverUrl, token, sync.lastRemoteEtag)
        val body = when (fetch) {
            is SnapshotFetch.NotModified -> {
                syncStore.recordSyncSuccess(fetch.etag ?: sync.lastRemoteEtag, sync.lastRemoteGeneratedAt, nowMs())
                return CapexSyncResult.NoNewSnapshot
            }
            is SnapshotFetch.Failed -> return CapexSyncResult.Failed(fetch.failure.toCapexFailure(), fetch.detail)
            is SnapshotFetch.Body -> fetch
        }

        val remote = RemoteSnapshotCodec.decode(body.json)
            ?: return CapexSyncResult.Failed(CapexFailure.REMOTE_BAD_PAYLOAD, "decode")
        if (remote.schemaVersion > SUPPORTED_SCHEMA) {
            return CapexSyncResult.Failed(CapexFailure.REMOTE_BAD_PAYLOAD, "schema ${remote.schemaVersion}")
        }
        // 同一个 generatedAt 已经处理过：不重复落库（服务端内容不变时 ETag 本会 304，这里是双保险）。
        val previousGenerated = sync.lastRemoteGeneratedAt
        if (!previousGenerated.isNullOrBlank() && remote.generatedAt.isNotBlank() &&
            remote.generatedAt <= previousGenerated
        ) {
            return CapexSyncResult.NoNewSnapshot
        }

        val mapped = CapexRemoteMapper.map(remote)
        if (mapped.payload.metrics.isEmpty() && mapped.payload.layers.isEmpty()) {
            return CapexSyncResult.Failed(CapexFailure.REMOTE_BAD_PAYLOAD, "empty")
        }
        val previous = latestPayload()
        val merged = mergeRemote(previous = previous, remote = mapped.payload)
        if (merged.metrics.isEmpty()) {
            return CapexSyncResult.Failed(CapexFailure.NO_DATA)
        }

        val entity = buildEntity(CapexMethod.REMOTE, merged)
        val id = try {
            commit(emptyList(), entity)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return CapexSyncResult.Failed(CapexFailure.DB_ERROR, e.javaClass.simpleName)
        }
        syncStore.recordSyncSuccess(body.etag, remote.generatedAt.ifBlank { null }, nowMs())
        val snapshot = entity.copy(id = id).toDomain()
            ?: return CapexSyncResult.Failed(CapexFailure.DB_ERROR, "decode-after-insert")
        CapexSyncResult.Synced(snapshot)
    }

    /**
     * 远端合并（优先级从高到低）：
     * 1. 本地 manual 永远保留；
     * 2. 远端 metric 覆盖同 code 的旧值；
     * 3. 远端没有的 code 保留旧值；
     * 4. layers/aiModel/aiUpdatedAt 仅当远端 `ai.updatedAt` 严格新于本地才替换。
     */
    private fun mergeRemote(previous: CapexPayload?, remote: CapexPayload): CapexPayload {
        val localManual = previous?.metrics.orEmpty().filterKeys { it in CapexMetricCodes.manual }
            .filterValues { it.method == MANUAL_METHOD }
        val merged = previous?.metrics.orEmpty().toMutableMap()
        // 远端带来的值覆盖旧的自动/AI/远端值，但绝不覆盖本地 manual。
        remote.metrics.forEach { (code, metric) ->
            if (merged[code]?.method == MANUAL_METHOD) return@forEach
            merged[code] = metric
        }
        localManual.forEach { (code, metric) -> merged[code] = metric }

        val remoteAiNewer = remote.aiUpdatedAt != null &&
            (previous?.aiUpdatedAt == null || remote.aiUpdatedAt > previous.aiUpdatedAt)
        val layers = if (remoteAiNewer && remote.layers.isNotEmpty()) remote.layers else previous?.layers.orEmpty()

        return CapexPayload(
            asOf = remote.asOf.ifBlank { previous?.asOf.orEmpty() },
            metrics = merged,
            layers = layers,
            warnings = if (remoteAiNewer) remote.warnings else previous?.warnings.orEmpty(),
            aiModel = if (remoteAiNewer) remote.aiModel ?: previous?.aiModel else previous?.aiModel,
            aiUpdatedAt = if (remoteAiNewer) remote.aiUpdatedAt else previous?.aiUpdatedAt,
            manualUpdatedAt = previous?.manualUpdatedAt,
        )
    }

    private fun SnapshotFailure.toCapexFailure(): CapexFailure = when (this) {
        SnapshotFailure.NOT_CONFIGURED -> CapexFailure.REMOTE_NOT_CONFIGURED
        SnapshotFailure.INSECURE_URL -> CapexFailure.REMOTE_INSECURE_URL
        SnapshotFailure.NETWORK -> CapexFailure.REMOTE_NETWORK
        SnapshotFailure.TIMEOUT -> CapexFailure.REMOTE_TIMEOUT
        SnapshotFailure.UNAUTHORIZED -> CapexFailure.REMOTE_UNAUTHORIZED
        SnapshotFailure.FORBIDDEN -> CapexFailure.REMOTE_FORBIDDEN
        SnapshotFailure.RATE_LIMITED -> CapexFailure.REMOTE_RATE_LIMITED
        SnapshotFailure.SERVER_ERROR -> CapexFailure.REMOTE_SERVER_ERROR
        SnapshotFailure.TOO_LARGE -> CapexFailure.REMOTE_TOO_LARGE
        SnapshotFailure.NOT_FOUND -> CapexFailure.REMOTE_NO_SNAPSHOT
        SnapshotFailure.BAD_PAYLOAD -> CapexFailure.REMOTE_BAD_PAYLOAD
    }

    // ---- 抓取 ----

    private data class AutoSpec(
        val metric: String,
        val series: String,
        val remoteId: String,
        val source: String,
        val unit: String,
        val tencent: Boolean,
    )

    private data class Bundle(
        val metrics: Map<String, CapexMetric>,
        val rows: List<MarketSeriesPointEntity>,
        val failed: Set<String>,
    )

    private data class Fetched(
        val spec: AutoSpec,
        val fetch: SeriesFetch,
    )

    private data class AiOk(
        val layers: Map<String, CapexLayerNote>,
        val summary: String?,
        val warnings: List<String>,
        val model: String?,
    )

    private data class PendingUpdate(
        val token: String,
        val rows: List<MarketSeriesPointEntity>,
        val entity: CapexSnapshotEntity,
    )

    private val specs: List<AutoSpec> = listOf(
        AutoSpec(CapexMetricCodes.DGS10, CapexSeriesCodes.DGS10, "DGS10", "FRED DGS10", "%", false),
        AutoSpec(CapexMetricCodes.BAA10Y, CapexSeriesCodes.BAA10Y, "BAA10Y", "FRED BAA10Y", "%", false),
        AutoSpec(CapexMetricCodes.HY_OAS, CapexSeriesCodes.HY_OAS, "BAMLH0A0HYM2", "FRED HY OAS (3Y)", "%", false),
        AutoSpec(CapexMetricCodes.IG_OAS, CapexSeriesCodes.IG_OAS, "BAMLC0A0CM", "FRED IG OAS (3Y)", "%", false),
        AutoSpec(CapexMetricCodes.CRWV, CapexSeriesCodes.CRWV, "usCRWV.AM", "腾讯 CRWV", "$", true),
        AutoSpec(CapexMetricCodes.ORCL, CapexSeriesCodes.ORCL, "usORCL.AM", "腾讯 ORCL", "$", true),
        AutoSpec(CapexMetricCodes.HYG, CapexSeriesCodes.HYG, "usHYG.AM", "腾讯 HYG", "$", true),
        AutoSpec(CapexMetricCodes.OBDC, CapexSeriesCodes.OBDC, "usOBDC.AM", "腾讯 OBDC", "$", true),
        AutoSpec(CapexMetricCodes.ARCC, CapexSeriesCodes.ARCC, "usARCC.AM", "腾讯 ARCC", "$", true),
    )

    private suspend fun fetchBundle(): Bundle = coroutineScope {
        val fetched = specs.map { spec ->
            async { fetchOne(spec) }
        }.awaitAll()
        val metrics = mutableMapOf<String, CapexMetric>()
        val rows = mutableListOf<MarketSeriesPointEntity>()
        val failed = mutableSetOf<String>()
        fetched.forEach { f ->
            when (val fetch = f.fetch) {
                is SeriesFetch.Updated -> {
                    val last = fetch.points.lastOrNull()
                    if (last == null) {
                        failed += f.spec.metric
                    } else {
                        rows += fetch.points.map {
                            MarketSeriesPointEntity(f.spec.series, it.epochDay, it.value)
                        }
                        metrics[f.spec.metric] = CapexMetric(
                            value = last.value,
                            unit = f.spec.unit,
                            asOf = LocalDate.ofEpochDay(last.epochDay).toString(),
                            source = f.spec.source,
                            method = "auto",
                        )
                    }
                }
                SeriesFetch.NotModified, SeriesFetch.Failed -> failed += f.spec.metric
            }
        }

        val pricing = capexRemote.fetchOpenRouterPricing()
        if (pricing == null) {
            failed += CapexMetricCodes.TOKEN_MEDIAN
            failed += CapexMetricCodes.TOKEN_MODELS
        } else {
            val day = today()
            metrics[CapexMetricCodes.TOKEN_MEDIAN] = CapexMetric(
                value = pricing.medianBlendedPerMillion,
                unit = "$/1M",
                asOf = day.toString(),
                source = "OpenRouter 付费模型",
                method = "auto",
            )
            metrics[CapexMetricCodes.TOKEN_MODELS] = CapexMetric(
                value = pricing.paidModels.toDouble(),
                unit = "个",
                asOf = day.toString(),
                source = "OpenRouter 付费模型",
                method = "auto",
            )
            rows += MarketSeriesPointEntity(
                CapexSeriesCodes.TOKEN_MEDIAN,
                day.toEpochDay(),
                pricing.medianBlendedPerMillion,
            )
        }
        Bundle(metrics, rows, failed)
    }

    private suspend fun fetchOne(spec: AutoSpec): Fetched {
        val latest = marketSeriesDao.latestDay(spec.series)
        val since = latest?.let { LocalDate.ofEpochDay(it).minusDays(7) }
        val fetch = if (spec.tencent) {
            capexRemote.fetchTencent(spec.remoteId, since ?: today().minusYears(2))
        } else {
            macroRemote.fetchFred(spec.remoteId, since, allowNegative = true)
        }
        return Fetched(spec, fetch)
    }

    // ---- 组装/存储 ----

    private fun mergeManual(previous: CapexPayload?, auto: Map<String, CapexMetric>): Map<String, CapexMetric> {
        val manual = previous?.metrics.orEmpty().filterKeys { it in CapexMetricCodes.manual }
        return auto + manual
    }

    private fun mergePayload(
        previous: CapexPayload?,
        autoMetrics: Map<String, CapexMetric>,
        layers: Map<String, CapexLayerNote>,
        warnings: List<String>,
        aiModel: String?,
        aiUpdatedAt: Long?,
    ): CapexPayload = CapexPayload(
        asOf = today().toString(),
        metrics = mergeManual(previous, autoMetrics),
        layers = layers,
        warnings = warnings,
        aiModel = aiModel,
        aiUpdatedAt = aiUpdatedAt,
        manualUpdatedAt = previous?.manualUpdatedAt,
    )

    private fun buildEntity(method: CapexMethod, payload: CapexPayload): CapexSnapshotEntity =
        CapexSnapshotEntity(
            createdAt = nowMs(),
            asOfEpochDay = today().toEpochDay(),
            method = method.name,
            payloadJson = CapexPayloadCodec.encode(payload),
            model = payload.aiModel,
            summary = payload.layers["financing"]?.summary ?: payload.layers["commercialization"]?.summary,
        )

    private suspend fun commit(rows: List<MarketSeriesPointEntity>, entity: CapexSnapshotEntity): Long =
        database.withTransaction {
            if (rows.isNotEmpty()) marketSeriesDao.applyBatch(emptyMap(), rows)
            snapshotDao.insert(entity)
        }

    private suspend fun latestPayload(): CapexPayload? =
        snapshotDao.latest()?.let { CapexPayloadCodec.decode(it.payloadJson) }

    private fun CapexSnapshotEntity.toDomain(): CapexSnapshot? {
        val payload = CapexPayloadCodec.decode(payloadJson) ?: return null
        val method = runCatching { CapexMethod.valueOf(method) }.getOrDefault(CapexMethod.AUTO)
        return CapexSnapshot(id, createdAt, asOfEpochDay, method, payload)
    }

    private fun manualUnit(code: String): String = when (code) {
        CapexMetricCodes.CLOUD_OPERATING_MARGIN, CapexMetricCodes.EX_FRONTIER_ORDER_GROWTH,
        CapexMetricCodes.COREWEAVE_YTM -> "%"
        CapexMetricCodes.PJM_CAPACITY_PRICE -> "$/MW-day"
        CapexMetricCodes.GEV_BACKLOG -> "\$B"
        CapexMetricCodes.EIA_MONTHLY_ADDITIONS -> "GW"
        else -> ""
    }

    private fun nowMs(): Long = nowMsOverride ?: System.currentTimeMillis()

    private fun today(): LocalDate = Instant.ofEpochMilli(nowMs()).atZone(ZoneOffset.UTC).toLocalDate()

    private companion object {
        /** 本地手动录入指标在 payload 里的 `method` 标记（服务端永不输出此值）。 */
        const val MANUAL_METHOD = "manual"

        /** 当前 App 能理解的最高远端契约版本；更高版本（破坏性改动）拒绝。 */
        const val SUPPORTED_SCHEMA = 1
    }
}
