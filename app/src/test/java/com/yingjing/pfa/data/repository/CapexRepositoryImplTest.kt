package com.yingjing.pfa.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yingjing.pfa.data.ai.AiProfile
import com.yingjing.pfa.data.ai.AiRemote
import com.yingjing.pfa.data.ai.AiSettings
import com.yingjing.pfa.data.ai.AiSettingsStore
import com.yingjing.pfa.data.capex.CapexSettingsStore
import com.yingjing.pfa.data.capex.CapexSyncState
import com.yingjing.pfa.data.local.AppDatabase
import com.yingjing.pfa.data.remote.CapexRemote
import com.yingjing.pfa.data.remote.CapexSnapshotRemote
import com.yingjing.pfa.data.remote.SnapshotFailure
import com.yingjing.pfa.data.remote.SnapshotFetch
import com.yingjing.pfa.data.remote.MacroSeriesRemote
import com.yingjing.pfa.data.remote.OpenRouterPricing
import com.yingjing.pfa.data.remote.SeriesFetch
import com.yingjing.pfa.domain.ai.AiChatResult
import com.yingjing.pfa.domain.ai.AiFailureKind
import com.yingjing.pfa.domain.ai.AiStreamEvent
import com.yingjing.pfa.domain.model.CapexMethod
import com.yingjing.pfa.domain.model.CapexMetricCodes
import com.yingjing.pfa.domain.model.CapexSeriesCodes
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.CapexFailure
import com.yingjing.pfa.domain.repository.CapexRefreshOutcome
import com.yingjing.pfa.domain.repository.CapexSyncResult
import com.yingjing.pfa.domain.repository.CapexUpdateResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class CapexRepositoryImplTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var macro: FakeMacro
    private lateinit var capex: FakeCapex
    private lateinit var ai: FakeAi
    private lateinit var settings: FakeSettings
    private lateinit var snapshotRemote: FakeSnapshotRemote
    private lateinit var syncStore: FakeSyncStore
    private lateinit var repo: CapexRepositoryImpl

    private val day = LocalDate.of(2026, 12, 7).toEpochDay()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        macro = FakeMacro(day)
        capex = FakeCapex(day)
        ai = FakeAi()
        settings = FakeSettings()
        snapshotRemote = FakeSnapshotRemote()
        syncStore = FakeSyncStore()
        repo = CapexRepositoryImpl(
            macroRemote = macro,
            capexRemote = capex,
            marketSeriesDao = db.marketSeriesDao(),
            snapshotDao = db.capexSnapshotDao(),
            database = db,
            aiRemote = ai,
            settingsStore = settings,
            snapshotRemote = snapshotRemote,
            syncStore = syncStore,
        )
        repo.nowMsOverride = 1_797_000_000_000
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun refreshAuto_writesSnapshotAndSeries() = runTest {
        val result = repo.refreshAuto()
        assertEquals(CapexRefreshOutcome.REFRESHED, result.outcome)
        assertEquals(CapexMethod.AUTO, result.snapshot?.method)
        assertEquals(5.07, result.snapshot?.payload?.metrics?.get(CapexMetricCodes.DGS10)?.value ?: 0.0, 0.001)
        assertEquals(day, db.marketSeriesDao().latestDay(CapexSeriesCodes.DGS10))
    }

    @Test
    fun updateWithAiFailure_keepsLatestSnapshotAndDoesNotWriteSeries() = runTest {
        val first = repo.refreshAuto().snapshot!!
        ai.result = AiChatResult.Failure(AiFailureKind.NETWORK, "offline")

        val result = repo.updateWithAi(preview = false)

        assertTrue(result is CapexUpdateResult.Failed)
        assertEquals(CapexFailure.AI_FAILED, (result as CapexUpdateResult.Failed).failure)
        assertEquals(first.id, db.capexSnapshotDao().latest()?.id)
        assertEquals(day, db.marketSeriesDao().latestDay(CapexSeriesCodes.DGS10))
    }

    @Test
    fun choosePreview_doesNotWriteUntilApplied() = runTest {
        repo.refreshAuto()
        val before = db.capexSnapshotDao().latest()!!.id

        val preview = repo.updateWithAi(preview = true)
        assertTrue(preview is CapexUpdateResult.Preview)
        val token = (preview as CapexUpdateResult.Preview).token
        assertEquals(before, db.capexSnapshotDao().latest()!!.id)

        val applied = repo.applyPending(token)
        assertTrue(applied is CapexUpdateResult.Applied)
        assertTrue(db.capexSnapshotDao().latest()!!.id > before)
    }

    @Test
    fun saveManual_keepsAutoValuesAndRecordsManualMethod() = runTest {
        repo.refreshAuto()

        val result = repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to 15.8))
        assertTrue(result is CapexUpdateResult.Applied)
        val snapshot = (result as CapexUpdateResult.Applied).snapshot
        assertEquals(CapexMethod.MANUAL, snapshot.method)
        assertEquals(5.07, snapshot.payload.metrics[CapexMetricCodes.DGS10]?.value ?: 0.0, 0.001)
        assertEquals(15.8, snapshot.payload.metrics[CapexMetricCodes.COREWEAVE_YTM]?.value ?: 0.0, 0.001)
    }

    @Test
    fun invalidAiJson_keepsLatestSnapshot() = runTest {
        repo.refreshAuto()
        val before = db.capexSnapshotDao().latest()!!.id
        ai.result = AiChatResult.Success("not json", "deepseek-chat", null, null)

        val result = repo.updateWithAi(preview = false)

        assertEquals(CapexFailure.AI_INVALID, (result as CapexUpdateResult.Failed).failure)
        assertEquals(before, db.capexSnapshotDao().latest()!!.id)
    }

    @Test
    fun aiPrompt_doesNotContainManualValues() = runTest {
        repo.refreshAuto()
        repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to 15.8))

        repo.updateWithAi(preview = false)

        val prompt = ai.lastRequest?.messages?.joinToString("\n") { it.content }.orEmpty()
        assertTrue(prompt.contains("dgs10"))
        assertTrue(!prompt.contains("15.8"))
    }

    private class FakeMacro(private val day: Long) : MacroSeriesRemote {
        override suspend fun fetchFred(id: String, since: LocalDate?, allowNegative: Boolean): SeriesFetch {
            val value = when (id) {
                "DGS10" -> 5.07
                "BAA10Y" -> 1.55
                "BAMLH0A0HYM2" -> 3.48
                "BAMLC0A0CM" -> 0.94
                else -> return SeriesFetch.Failed
            }
            return SeriesFetch.Updated(listOf(SeriesPoint(day - 1, value), SeriesPoint(day, value)))
        }

        override suspend fun fetchCboe(code: String, ifModifiedSince: String?): SeriesFetch = SeriesFetch.Failed
        override suspend fun fetchSinaFutures(symbol: String, since: LocalDate?): SeriesFetch = SeriesFetch.Failed
        override suspend fun fetchHashRate(since: LocalDate?): SeriesFetch = SeriesFetch.Failed
    }

    private class FakeCapex(private val day: Long) : CapexRemote {
        override suspend fun fetchTencent(code: String, since: LocalDate): SeriesFetch =
            SeriesFetch.Updated(listOf(SeriesPoint(day, 52.68)))

        override suspend fun fetchOpenRouterPricing(): OpenRouterPricing = OpenRouterPricing(3.92, 468)
    }

    private class FakeAi : AiRemote {
        var result: AiChatResult = AiChatResult.Success(VALID_JSON, "deepseek-chat", null, null)
        var lastRequest: com.yingjing.pfa.data.ai.AiChatRequest? = null
        override suspend fun complete(request: com.yingjing.pfa.data.ai.AiChatRequest): AiChatResult {
            lastRequest = request
            return result
        }
        override fun stream(request: com.yingjing.pfa.data.ai.AiChatRequest): Flow<AiStreamEvent> = emptyFlow()
    }

    // ---- 云端同步 ----

    private fun remoteJson(
        asOf: String = "2026-12-05",
        generatedAt: String = "2026-12-08T07:02:11+08:00",
        dgs10: Double = 5.11,
        ytm: Double? = 15.8,
        aiUpdatedAt: String? = "2026-12-08T07:02:03+08:00",
        withLayers: Boolean = true,
    ): String {
        val dgs = """{"value":$dgs10,"unit":"%","asOf":"$asOf","source":"FRED DGS10","method":"auto",""" +
            """"provenance":{"kind":"official","url":"https://fred.stlouisfed.org/series/DGS10",""" +
            """"retrievedAt":"2026-12-08T07:01:44+08:00"}}"""
        val ytmJson = ytm?.let {
            ""","coreweave_ytm":{"value":$it,"unit":"%","asOf":"2026-11-28","source":"search",""" +
                """"method":"search","confidence":0.62,"stale":true}"""
        }.orEmpty()
        val layers = if (withLayers) {
            ""","layers":{"commercialization":{"summary":"云端商业化"},""" +
                """"financing":{"summary":"云端融资"},"token":{"summary":"云端 Token"},""" +
                """"power":{"summary":"云端电力"}}"""
        } else {
            ""
        }
        val ai = aiUpdatedAt?.let { ""","ai":{"model":"deepseek-chat","updatedAt":"$it"}""" }.orEmpty()
        return """{"schemaVersion":1,"snapshotId":"snap_1","asOf":"$asOf",""" +
            """"generatedAt":"$generatedAt","status":"partial",""" +
            """"metrics":{"dgs10":$dgs$ytmJson}$ai$layers,"warnings":[]}"""
    }

    private suspend fun configureSync() {
        syncStore.setServerUrl("https://capex.example.com")
        syncStore.setSyncToken("app-token")
    }

    @Test
    fun pullRemote_writesRemoteSnapshotAndRecordsWatermark() = runTest {
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(), "\"etag-1\"", 1)

        val result = repo.pullRemote()

        assertTrue(result is CapexSyncResult.Synced)
        val snapshot = (result as CapexSyncResult.Synced).snapshot
        assertEquals(CapexMethod.REMOTE, snapshot.method)
        assertEquals(5.11, snapshot.payload.metrics.getValue(CapexMetricCodes.DGS10).value, 1e-9)
        assertEquals("remote", snapshot.payload.metrics.getValue(CapexMetricCodes.DGS10).method)
        assertEquals("https://capex.example.com", snapshotRemote.lastUrl)
        assertEquals("app-token", snapshotRemote.lastToken)
        val state = syncStore.syncState.first()
        assertEquals("\"etag-1\"", state.lastRemoteEtag)
        assertEquals("2026-12-08T07:02:11+08:00", state.lastRemoteGeneratedAt)
        assertTrue((state.lastSyncAt ?: 0) > 0)
    }

    @Test
    fun pullRemote_notConfigured() = runTest {
        assertEquals(
            CapexFailure.REMOTE_NOT_CONFIGURED,
            (repo.pullRemote() as CapexSyncResult.Failed).failure,
        )
    }

    @Test
    fun pullRemote_missingTokenIsNotConfigured() = runTest {
        syncStore.setServerUrl("https://capex.example.com")
        assertEquals(
            CapexFailure.REMOTE_NOT_CONFIGURED,
            (repo.pullRemote() as CapexSyncResult.Failed).failure,
        )
    }

    @Test
    fun pullRemote_insecureUrlIsRejectedBeforeRequest() = runTest {
        syncStore.setServerUrl("http://capex.example.com")
        syncStore.setSyncToken("tok")
        assertEquals(
            CapexFailure.REMOTE_INSECURE_URL,
            (repo.pullRemote() as CapexSyncResult.Failed).failure,
        )
        assertEquals(null, snapshotRemote.lastUrl)
    }

    @Test
    fun pullRemote_notModifiedKeepsLocalSnapshot() = runTest {
        repo.refreshAuto()
        val before = db.capexSnapshotDao().latest()!!.id
        configureSync()
        snapshotRemote.result = SnapshotFetch.NotModified("\"e\"")

        assertEquals(CapexSyncResult.NoNewSnapshot, repo.pullRemote())
        assertEquals(before, db.capexSnapshotDao().latest()!!.id)
    }

    @Test
    fun pullRemote_sameOrOlderGeneratedAtIsIgnored() = runTest {
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(generatedAt = "2026-12-08T07:00:00+08:00"), "\"e1\"", 1)
        repo.pullRemote()
        val afterFirst = db.capexSnapshotDao().latest()!!.id

        snapshotRemote.result = SnapshotFetch.Body(
            remoteJson(generatedAt = "2026-12-08T07:00:00+08:00", dgs10 = 9.99),
            "\"e2\"",
            1,
        )
        assertEquals(CapexSyncResult.NoNewSnapshot, repo.pullRemote())
        assertEquals(afterFirst, db.capexSnapshotDao().latest()!!.id)
    }

    @Test
    fun pullRemote_localManualValueWins() = runTest {
        repo.refreshAuto()
        repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to 12.34))
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(ytm = 15.8), "\"e\"", 1)

        val synced = repo.pullRemote() as CapexSyncResult.Synced

        val metric = synced.snapshot.payload.metrics.getValue(CapexMetricCodes.COREWEAVE_YTM)
        assertEquals(12.34, metric.value, 1e-9)
        assertEquals("manual", metric.method)
        assertEquals(5.11, synced.snapshot.payload.metrics.getValue(CapexMetricCodes.DGS10).value, 1e-9)
    }

    @Test
    fun pullRemote_missingRemoteCodeKeepsLastGood() = runTest {
        repo.refreshAuto()
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(), "\"e\"", 1)

        val synced = repo.pullRemote() as CapexSyncResult.Synced

        val baa = synced.snapshot.payload.metrics[CapexMetricCodes.BAA10Y]
        assertEquals(1.55, baa?.value ?: 0.0, 1e-9)
    }

    @Test
    fun pullRemote_olderRemoteLayersKeepLocal() = runTest {
        repo.refreshAuto()
        repo.updateWithAi(preview = false)
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(aiUpdatedAt = "2020-01-01T00:00:00+08:00"), "\"e\"", 1)

        val synced = repo.pullRemote() as CapexSyncResult.Synced
        assertEquals("待录入", synced.snapshot.payload.layers.getValue("commercialization").summary)
    }

    @Test
    fun pullRemote_newerRemoteLayersReplaceLocal() = runTest {
        repo.refreshAuto()
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(aiUpdatedAt = "2099-01-01T00:00:00+08:00"), "\"e\"", 1)

        val synced = repo.pullRemote() as CapexSyncResult.Synced
        assertEquals("云端商业化", synced.snapshot.payload.layers.getValue("commercialization").summary)
    }

    @Test
    fun pullRemote_badPayloadKeepsLocalSnapshot() = runTest {
        repo.refreshAuto()
        val before = db.capexSnapshotDao().latest()!!.id
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body("not json", null, 1)

        assertEquals(
            CapexFailure.REMOTE_BAD_PAYLOAD,
            (repo.pullRemote() as CapexSyncResult.Failed).failure,
        )
        assertEquals(before, db.capexSnapshotDao().latest()!!.id)
    }

    @Test
    fun pullRemote_newerSchemaIsRejected() = runTest {
        configureSync()
        val json = remoteJson().replace("\"schemaVersion\":1", "\"schemaVersion\":2")
        snapshotRemote.result = SnapshotFetch.Body(json, null, 2)
        assertEquals(
            CapexFailure.REMOTE_BAD_PAYLOAD,
            (repo.pullRemote() as CapexSyncResult.Failed).failure,
        )
    }

    @Test
    fun pullRemote_httpFailureKeepsLocalSnapshot() = runTest {
        repo.refreshAuto()
        val before = db.capexSnapshotDao().latest()!!.id
        configureSync()
        snapshotRemote.result = SnapshotFetch.Failed(SnapshotFailure.UNAUTHORIZED)

        assertEquals(
            CapexFailure.REMOTE_UNAUTHORIZED,
            (repo.pullRemote() as CapexSyncResult.Failed).failure,
        )
        assertEquals(before, db.capexSnapshotDao().latest()!!.id)
    }

    @Test
    fun undoLatest_clearsWatermarkSoSnapshotCanBePulledAgain() = runTest {
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(), "\"e1\"", 1)
        val synced = repo.pullRemote() as CapexSyncResult.Synced
        assertTrue((syncStore.syncState.first().lastRemoteGeneratedAt ?: "").isNotBlank())

        assertTrue(repo.undoLatest(synced.snapshot.id))

        val state = syncStore.syncState.first()
        assertEquals(null, state.lastRemoteGeneratedAt)
        assertEquals(null, state.lastRemoteEtag)
    }

    @Test
    fun saveManual_withNullClearsManualValue() = runTest {
        repo.refreshAuto()
        repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to 12.34))
        assertTrue(
            repo.observeLatest().first()?.payload?.metrics?.get(CapexMetricCodes.COREWEAVE_YTM)?.method == "manual",
        )

        val result = repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to null))

        assertTrue(result is CapexUpdateResult.Applied)
        val metrics = (result as CapexUpdateResult.Applied).snapshot.payload.metrics
        // 清掉手动值后该指标直接缺席，等云端补；其他自动值不受影响。
        assertTrue(!metrics.containsKey(CapexMetricCodes.COREWEAVE_YTM))
        assertEquals(5.07, metrics[CapexMetricCodes.DGS10]?.value ?: 0.0, 1e-9)
    }

    @Test
    fun saveManual_withNullDoesNotClearRemoteValue() = runTest {
        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(ytm = 15.8), "\"e\"", 1)
        repo.pullRemote()

        val result = repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to null))

        // 远端值不是「手动」，留空不应把它删掉。
        val metrics = (result as CapexUpdateResult.Applied).snapshot.payload.metrics
        assertEquals(15.8, metrics.getValue(CapexMetricCodes.COREWEAVE_YTM).value, 1e-9)
    }

    @Test
    fun clearedManualValueIsRefilledByNextSync() = runTest {
        repo.refreshAuto()
        repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to 12.34))
        repo.saveManual(mapOf(CapexMetricCodes.COREWEAVE_YTM to null))

        configureSync()
        snapshotRemote.result = SnapshotFetch.Body(remoteJson(ytm = 15.8), "\"e\"", 1)
        val synced = repo.pullRemote() as CapexSyncResult.Synced

        // 清除后云端值可以重新落库，这正是「改用云端」要的效果。
        assertEquals(15.8, synced.snapshot.payload.metrics.getValue(CapexMetricCodes.COREWEAVE_YTM).value, 1e-9)
    }

    private class FakeSnapshotRemote : CapexSnapshotRemote {
        var result: SnapshotFetch = SnapshotFetch.Failed(SnapshotFailure.NETWORK)
        var lastUrl: String? = null
        var lastToken: String? = null
        var lastEtag: String? = null

        override suspend fun fetchLatest(serverUrl: String, token: String, etag: String?): SnapshotFetch {
            lastUrl = serverUrl
            lastToken = token
            lastEtag = etag
            return result
        }
    }

    private class FakeSyncStore : CapexSettingsStore {
        private val state = MutableStateFlow(CapexSyncState())
        private var token: String? = null

        override val previewBeforeApply: Flow<Boolean> = flowOf(false)
        override suspend fun setPreviewBeforeApply(value: Boolean) = Unit
        override val syncState: Flow<CapexSyncState> = state.asStateFlow()
        override suspend fun setServerUrl(url: String) {
            state.value = state.value.copy(serverUrl = url.trim().trimEnd('/'))
        }
        override suspend fun recordSyncSuccess(etag: String?, generatedAt: String?, atMs: Long) {
            state.value = state.value.copy(
                lastRemoteEtag = etag,
                lastRemoteGeneratedAt = generatedAt,
                lastSyncAt = atMs,
            )
        }
        override suspend fun clearRemoteWatermark() {
            state.value = state.value.copy(lastRemoteEtag = null, lastRemoteGeneratedAt = null, lastSyncAt = null)
        }
        override suspend fun syncToken(): String? = token
        override suspend fun setSyncToken(value: String) { token = value.ifBlank { null } }
        override suspend fun clearSyncToken(): Boolean { token = null; return true }
    }

    private class FakeSettings : AiSettingsStore {
        private val settingsFlow = MutableStateFlow(
            AiSettings(
                baseUrl = "https://api.deepseek.com/v1",
                model = "deepseek-chat",
                consented = true,
            ),
        )
        override val profiles: Flow<List<AiProfile>> = flowOf(emptyList())
        override val activeProfileId: Flow<String?> = flowOf("preset_deepseek")
        override val settings: Flow<AiSettings> = settingsFlow.asStateFlow()
        override val consented: Flow<Boolean> = flowOf(true)
        override suspend fun saveProfile(profile: AiProfile) = Unit
        override suspend fun deleteProfile(profileId: String): Boolean = false
        override suspend fun setActiveProfile(profileId: String?) = Unit
        override suspend fun setApiKey(profileId: String, raw: String?) = Unit
        override suspend fun hasApiKey(profileId: String): Boolean = true
        override suspend fun apiKey(profileId: String): String = "test-key"
        override suspend fun apiKey(): String = "test-key"
        override suspend fun setConsented(value: Boolean) = Unit
    }

    private companion object {
        val VALID_JSON = """
            {"summary":"四层观察","layers":{
              "commercialization":{"summary":"待录入","warnings":[]},
              "financing":{"summary":"10Y 在 5% 上方","warnings":[]},
              "token":{"summary":"Token 价格下行","warnings":[]},
              "power":{"summary":"待录入","warnings":[]}
            },"warnings":[]}
        """.trimIndent()
    }
}
