package com.yingjing.pfa.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yingjing.pfa.data.ai.AiProfile
import com.yingjing.pfa.data.ai.AiRemote
import com.yingjing.pfa.data.ai.AiSettings
import com.yingjing.pfa.data.ai.AiSettingsStore
import com.yingjing.pfa.data.local.AppDatabase
import com.yingjing.pfa.data.remote.CapexRemote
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
import com.yingjing.pfa.domain.repository.CapexUpdateResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
        repo = CapexRepositoryImpl(
            macroRemote = macro,
            capexRemote = capex,
            marketSeriesDao = db.marketSeriesDao(),
            snapshotDao = db.capexSnapshotDao(),
            database = db,
            aiRemote = ai,
            settingsStore = settings,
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
