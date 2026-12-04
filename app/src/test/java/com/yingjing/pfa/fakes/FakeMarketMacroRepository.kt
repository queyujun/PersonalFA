package com.yingjing.pfa.fakes

import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.MacroRefreshOutcome
import com.yingjing.pfa.domain.repository.MacroRefreshResult
import com.yingjing.pfa.domain.repository.MacroSyncState
import com.yingjing.pfa.domain.repository.MarketMacroRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** 内存版宏观仓库：预置原始序列、记录 refresh 调用、指定刷新结果。 */
class FakeMarketMacroRepository : MarketMacroRepository {
    private val data = MutableStateFlow<Map<String, List<SeriesPoint>>>(emptyMap())
    override val syncState = MutableStateFlow(MacroSyncState())

    val refreshCalls = mutableListOf<Boolean>()
    var nextResult = MacroRefreshResult(MacroRefreshOutcome.REFRESHED)

    fun seed(code: String, points: List<SeriesPoint>) {
        data.value = data.value + (code to points)
    }

    override fun observeSeries(codes: List<String>, fromDay: Long?): Flow<Map<String, List<SeriesPoint>>> =
        data.map { all ->
            all.filterKeys { it in codes }
                .mapValues { (_, pts) -> if (fromDay == null) pts else pts.filter { it.epochDay >= fromDay } }
                .filterValues { it.isNotEmpty() }
        }

    override suspend fun refresh(force: Boolean): MacroRefreshResult {
        refreshCalls += force
        return nextResult
    }
}
