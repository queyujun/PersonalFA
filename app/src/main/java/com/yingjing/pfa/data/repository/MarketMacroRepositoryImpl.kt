package com.yingjing.pfa.data.repository

import android.util.Log
import com.yingjing.pfa.data.local.AppMetaDao
import com.yingjing.pfa.data.local.AppMetaEntity
import com.yingjing.pfa.data.local.MarketSeriesDao
import com.yingjing.pfa.data.local.MarketSeriesPointEntity
import com.yingjing.pfa.data.remote.DefaultMacroSeriesRemote
import com.yingjing.pfa.data.remote.MacroSeriesRemote
import com.yingjing.pfa.data.remote.SeriesFetch
import com.yingjing.pfa.di.ApplicationScope
import com.yingjing.pfa.domain.model.MacroRawSeries
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.MacroRefreshOutcome
import com.yingjing.pfa.domain.repository.MacroRefreshResult
import com.yingjing.pfa.domain.repository.MacroSyncState
import com.yingjing.pfa.domain.repository.MarketMacroRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MarketMacroRepositoryImpl @Inject constructor(
    private val remote: MacroSeriesRemote,
    private val dao: MarketSeriesDao,
    private val appMetaDao: AppMetaDao,
    @ApplicationScope private val appScope: CoroutineScope,
) : MarketMacroRepository {

    private val _syncState = MutableStateFlow(MacroSyncState())
    override val syncState: StateFlow<MacroSyncState> = _syncState.asStateFlow()

    private val lock = Mutex()
    private var inFlight: Deferred<MacroRefreshResult>? = null

    internal var nowMsOverride: Long? = null

    private fun nowMs(): Long = nowMsOverride ?: System.currentTimeMillis()

    private fun today(): LocalDate = Instant.ofEpochMilli(nowMs()).atZone(ZoneOffset.UTC).toLocalDate()

    override fun observeSeries(codes: List<String>, fromDay: Long?): Flow<Map<String, List<SeriesPoint>>> =
        (if (fromDay == null) dao.observeSeries(codes) else dao.observeSeriesSince(codes, fromDay))
            .map { rows -> rows.groupBy({ it.seriesCode }, { SeriesPoint(it.epochDay, it.value) }) }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()

    override suspend fun refresh(force: Boolean): MacroRefreshResult {
        val result = joinOrStart(force).await()
        return if (force && result.outcome == MacroRefreshOutcome.SKIPPED) joinOrStart(true).await() else result
    }

    private suspend fun joinOrStart(force: Boolean): Deferred<MacroRefreshResult> = lock.withLock {
        inFlight?.takeIf { it.isActive } ?: appScope.async { runRefresh(force) }.also { inFlight = it }
    }

    private suspend fun runRefresh(force: Boolean): MacroRefreshResult {
        loadPersistedState()
        if (!force && !isStale()) {
            return MacroRefreshResult(MacroRefreshOutcome.SKIPPED, _syncState.value.failedCodes)
        }
        _syncState.update { it.copy(refreshing = true) }
        return try {
            persist(fetchAll())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "market macro refresh failed: ${e.javaClass.simpleName}")
            val failed = ALL_CODES.toSet()
            recordAttempt(failed, success = false)
            MacroRefreshResult(MacroRefreshOutcome.FAILED, failed)
        } finally {
            _syncState.update { it.copy(refreshing = false) }
        }
    }

    private data class Fetched(val raw: MacroRawSeries, val localLatest: Long?, val fetch: SeriesFetch)

    private suspend fun fetchAll(): List<Fetched> = coroutineScope {
        MacroRawSeries.entries.map { raw -> async { fetchOne(raw) } }.awaitAll()
    }

    private suspend fun fetchOne(raw: MacroRawSeries): Fetched {
        val latest = dao.latestDay(raw.code)
        val since = latest?.let { LocalDate.ofEpochDay(it).minusDays(OVERLAP_DAYS) }
        val fetch = when (raw.source) {
            com.yingjing.pfa.domain.model.RawSource.FRED_SIGNED ->
                remote.fetchFred(raw.sourceId, since, allowNegative = true)

            com.yingjing.pfa.domain.model.RawSource.CBOE -> {
                val lastModified = if (latest != null) appMetaDao.get(lastModifiedKey(raw.code)) else null
                val primary = remote.fetchCboe(raw.sourceId, lastModified)
                if (primary != SeriesFetch.Failed) {
                    primary
                } else {
                    val fallback = DefaultMacroSeriesRemote.fredFallback(raw.sourceId)
                    if (fallback == null) SeriesFetch.Failed
                    else remote.fetchFred(fallback, since, allowNegative = false)
                }
            }

            com.yingjing.pfa.domain.model.RawSource.SINA_FUTURES ->
                remote.fetchSinaFutures(raw.sourceId, since)

            com.yingjing.pfa.domain.model.RawSource.BLOCKCHAIN ->
                remote.fetchHashRate(since)
        }
        return Fetched(raw, latest, fetch)
    }

    private suspend fun persist(fetched: List<Fetched>): MacroRefreshResult {
        val replaced = mutableMapOf<String, List<MarketSeriesPointEntity>>()
        val upserted = mutableListOf<MarketSeriesPointEntity>()
        val failed = mutableSetOf<String>()
        fetched.forEach { (raw, localLatest, fetch) ->
            when (fetch) {
                is SeriesFetch.Updated -> {
                    val rows = fetch.points.map { MarketSeriesPointEntity(raw.code, it.epochDay, it.value) }
                    when {
                        localLatest == null && fetch.replaceAll -> replaced[raw.code] = rows
                        localLatest == null -> upserted += rows
                        else -> upserted += rows.filter { it.epochDay >= localLatest - REVISION_WINDOW_DAYS }
                    }
                }
                SeriesFetch.NotModified -> Unit
                SeriesFetch.Failed -> failed += raw.code
            }
        }
        dao.applyBatch(replaced, upserted)
        fetched.forEach { (raw, _, fetch) ->
            val lm = (fetch as? SeriesFetch.Updated)?.lastModified
            if (lm != null) appMetaDao.put(AppMetaEntity(lastModifiedKey(raw.code), lm))
        }
        val outcome = when {
            failed.isEmpty() -> MacroRefreshOutcome.REFRESHED
            failed.size == fetched.size -> MacroRefreshOutcome.FAILED
            else -> MacroRefreshOutcome.PARTIAL
        }
        recordAttempt(failed, success = outcome != MacroRefreshOutcome.FAILED)
        return MacroRefreshResult(outcome, failed)
    }

    private suspend fun recordAttempt(failed: Set<String>, success: Boolean) {
        val now = nowMs()
        appMetaDao.put(AppMetaEntity(KEY_LAST_ATTEMPT, now.toString()))
        appMetaDao.put(AppMetaEntity(KEY_FAILED, failed.sorted().joinToString(",")))
        if (success) appMetaDao.put(AppMetaEntity(KEY_LAST_SUCCESS, now.toString()))
        _syncState.update {
            it.copy(failedCodes = failed, lastSuccessMs = if (success) now else it.lastSuccessMs)
        }
    }

    private suspend fun loadPersistedState() {
        val failed = appMetaDao.get(KEY_FAILED).orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        val lastSuccess = appMetaDao.get(KEY_LAST_SUCCESS)?.toLongOrNull()
        _syncState.update { it.copy(failedCodes = failed, lastSuccessMs = lastSuccess) }
    }

    private suspend fun isStale(): Boolean {
        val lastAttempt = appMetaDao.get(KEY_LAST_ATTEMPT)?.toLongOrNull() ?: return true
        val elapsed = nowMs() - lastAttempt
        if (elapsed < 0 || elapsed >= FRESHNESS_MS) return true
        val missing = ALL_CODES.count { dao.latestDay(it) == null }
        if (missing == ALL_CODES.size) return true
        if (elapsed < RETRY_AFTER_FAILURE_MS) return false
        return _syncState.value.failedCodes.isNotEmpty() || missing > 0
    }

    companion object {
        private const val TAG = "MarketMacro"

        const val FRESHNESS_MS: Long = 4 * 60 * 60 * 1000L
        const val RETRY_AFTER_FAILURE_MS: Long = 60 * 60 * 1000L
        private const val OVERLAP_DAYS: Long = 7
        private const val REVISION_WINDOW_DAYS: Long = 30

        const val KEY_LAST_ATTEMPT = "macro_last_attempt_ms"
        const val KEY_LAST_SUCCESS = "macro_last_success_ms"
        const val KEY_FAILED = "macro_failed_codes"

        fun lastModifiedKey(code: String) = "macro_lm_$code"

        val ALL_CODES: List<String> = MacroRawSeries.entries.map { it.code }
    }
}
