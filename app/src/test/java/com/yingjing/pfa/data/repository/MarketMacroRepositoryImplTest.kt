package com.yingjing.pfa.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yingjing.pfa.data.local.AppDatabase
import com.yingjing.pfa.data.local.AppMetaEntity
import com.yingjing.pfa.data.remote.MacroSeriesRemote
import com.yingjing.pfa.data.remote.SeriesFetch
import com.yingjing.pfa.domain.model.MacroRawSeries
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.MacroRefreshOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class MarketMacroRepositoryImplTest {

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var remote: FakeMacroSeriesRemote
    private lateinit var repo: MarketMacroRepositoryImpl
    private val now = 1_796_300_000_000L

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        remote = FakeMacroSeriesRemote()
        repo = MarketMacroRepositoryImpl(remote, db.marketSeriesDao(), db.appMetaDao(), scope).apply {
            nowMsOverride = now
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test
    fun `first refresh stores all raw series`() = runBlocking {
        val result = repo.refresh()
        assertEquals(MacroRefreshOutcome.REFRESHED, result.outcome)
        val all = repo.observeSeries(MarketMacroRepositoryImpl.ALL_CODES).first()
        assertEquals(MarketMacroRepositoryImpl.ALL_CODES.toSet(), all.keys)
        assertEquals(10, MarketMacroRepositoryImpl.ALL_CODES.size)
        assertNull(remote.fredCalls.first().since)
        assertNull(remote.cboeCalls.first().ifModifiedSince)
        assertNull(remote.hashCalls.first())
        assertNull(remote.sinaCalls.first().since)
    }

    @Test
    fun `freshness window skips unless forced`() = runBlocking {
        repo.refresh()
        val calls = remote.totalCalls.get()
        repo.nowMsOverride = now + 60_000
        assertEquals(MacroRefreshOutcome.SKIPPED, repo.refresh().outcome)
        assertEquals(calls, remote.totalCalls.get())
        assertEquals(MacroRefreshOutcome.REFRESHED, repo.refresh(force = true).outcome)
        assertTrue(remote.totalCalls.get() > calls)
    }

    @Test
    fun `stale refresh sends conditional and incremental requests`() = runBlocking {
        remote.lastModified = "LM-1"
        repo.refresh()
        remote.fredCalls.clear()
        remote.cboeCalls.clear()
        remote.hashCalls.clear()
        remote.sinaCalls.clear()
        repo.nowMsOverride = now + MarketMacroRepositoryImpl.FRESHNESS_MS + 1
        repo.refresh()
        assertEquals("LM-1", remote.cboeCalls.first().ifModifiedSince)
        assertEquals(LocalDate.ofEpochDay(FakeMacroSeriesRemote.LAST_DAY - 7), remote.fredCalls.first().since)
        assertEquals(LocalDate.ofEpochDay(FakeMacroSeriesRemote.LAST_DAY - 7), remote.hashCalls.first())
        assertEquals(LocalDate.ofEpochDay(FakeMacroSeriesRemote.LAST_DAY - 7), remote.sinaCalls.first().since)
    }

    @Test
    fun `cboe failure falls back to fred vxvcls`() = runBlocking {
        remote.cboeFails = true
        remote.fredCalls.clear()
        repo.refresh()
        assertTrue(remote.fredCalls.any { it.id == "VXVCLS" })
    }

    @Test
    fun `partial failure keeps old rows and records codes`() = runBlocking {
        repo.refresh()
        val before = db.marketSeriesDao().series(MacroRawSeries.COPPER.code)
        remote.sinaOverride = { symbol -> if (symbol == "CAD") SeriesFetch.Failed else null }
        val result = repo.refresh(force = true)
        assertEquals(MacroRefreshOutcome.PARTIAL, result.outcome)
        assertEquals(setOf(MacroRawSeries.COPPER.code), result.failedCodes)
        assertEquals(setOf(MacroRawSeries.COPPER.code), repo.syncState.value.failedCodes)
        assertEquals(before, db.marketSeriesDao().series(MacroRawSeries.COPPER.code))
        assertEquals(MacroRawSeries.COPPER.code, db.appMetaDao().get(MarketMacroRepositoryImpl.KEY_FAILED))
    }

    @Test
    fun `all failed reports failed and empty cache retries`() = runBlocking {
        remote.failAll = true
        assertEquals(MacroRefreshOutcome.FAILED, repo.refresh().outcome)
        repo.nowMsOverride = now + 1_000
        remote.failAll = false
        assertEquals(MacroRefreshOutcome.REFRESHED, repo.refresh().outcome)
    }

    @Test
    fun `not modified keeps cached rows`() = runBlocking {
        repo.refresh()
        val before = db.marketSeriesDao().series(MacroRawSeries.VIX3M.code)
        remote.cboeNotModified = true
        repo.refresh(force = true)
        assertEquals(before, db.marketSeriesDao().series(MacroRawSeries.VIX3M.code))
    }

    @Test
    fun `observed series can be filtered by day`() = runBlocking {
        repo.refresh()
        val last = FakeMacroSeriesRemote.LAST_DAY
        val recent = repo.observeSeries(listOf(MacroRawSeries.NFCI.code), fromDay = last - 1).first()
        assertEquals(listOf(last - 1, last), recent.getValue(MacroRawSeries.NFCI.code).map { it.epochDay })
    }

    @Test
    fun `persisted failed codes are restored`() = runBlocking {
        db.appMetaDao().put(AppMetaEntity(MarketMacroRepositoryImpl.KEY_FAILED, "mc_copper,mc_hash"))
        db.appMetaDao().put(AppMetaEntity(MarketMacroRepositoryImpl.KEY_LAST_ATTEMPT, now.toString()))
        db.marketSeriesDao().upsertAll(
            MarketMacroRepositoryImpl.ALL_CODES.map {
                com.yingjing.pfa.data.local.MarketSeriesPointEntity(it, 1, 1.0)
            },
        )
        assertEquals(MacroRefreshOutcome.SKIPPED, repo.refresh().outcome)
        assertEquals(setOf("mc_copper", "mc_hash"), repo.syncState.value.failedCodes)
        assertFalse(repo.syncState.value.refreshing)
    }
}

/** 可编程假远端：默认每个序列返回 3 个点（LAST_DAY-2..LAST_DAY）。 */
private class FakeMacroSeriesRemote : MacroSeriesRemote {
    data class FredCall(val id: String, val since: LocalDate?, val allowNegative: Boolean)
    data class CboeCall(val code: String, val ifModifiedSince: String?)
    data class SinaCall(val symbol: String, val since: LocalDate?)

    val fredCalls = java.util.Collections.synchronizedList(mutableListOf<FredCall>())
    val cboeCalls = java.util.Collections.synchronizedList(mutableListOf<CboeCall>())
    val sinaCalls = java.util.Collections.synchronizedList(mutableListOf<SinaCall>())
    val hashCalls = java.util.Collections.synchronizedList(mutableListOf<LocalDate?>())
    val totalCalls = java.util.concurrent.atomic.AtomicInteger()

    var lastModified: String? = null
    var cboeFails = false
    var cboeNotModified = false
    var failAll = false
    var sinaOverride: (String) -> SeriesFetch? = { null }

    private fun points() = (LAST_DAY - 2..LAST_DAY).map { SeriesPoint(it, 10.0 + (it - LAST_DAY + 2)) }

    override suspend fun fetchFred(id: String, since: LocalDate?, allowNegative: Boolean): SeriesFetch {
        totalCalls.incrementAndGet()
        fredCalls += FredCall(id, since, allowNegative)
        if (failAll) return SeriesFetch.Failed
        return SeriesFetch.Updated(points())
    }

    override suspend fun fetchCboe(code: String, ifModifiedSince: String?): SeriesFetch {
        totalCalls.incrementAndGet()
        cboeCalls += CboeCall(code, ifModifiedSince)
        if (failAll || cboeFails) return SeriesFetch.Failed
        if (cboeNotModified) return SeriesFetch.NotModified
        return SeriesFetch.Updated(points(), replaceAll = true, lastModified = lastModified)
    }

    override suspend fun fetchSinaFutures(symbol: String, since: LocalDate?): SeriesFetch {
        totalCalls.incrementAndGet()
        sinaCalls += SinaCall(symbol, since)
        if (failAll) return SeriesFetch.Failed
        return sinaOverride(symbol) ?: SeriesFetch.Updated(points())
    }

    override suspend fun fetchHashRate(since: LocalDate?): SeriesFetch {
        totalCalls.incrementAndGet()
        hashCalls += since
        if (failAll) return SeriesFetch.Failed
        return SeriesFetch.Updated(points())
    }

    companion object {
        val LAST_DAY: Long = LocalDate.of(2026, 12, 2).toEpochDay()
    }
}
