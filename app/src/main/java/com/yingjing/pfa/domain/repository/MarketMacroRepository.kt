package com.yingjing.pfa.domain.repository

import com.yingjing.pfa.domain.model.SeriesPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 市场状态仪表盘的宏观数据仓库：本地缓存 + 按需刷新。
 *
 * 与恐慌指数仓库共用 `market_series_points` 表（不同 seriesCode），因此**无需数据库迁移**。
 * 刷新策略一致：4 小时新鲜度、失败 1 小时重试、并发合并、应用级作用域执行。
 */
interface MarketMacroRepository {

    val syncState: StateFlow<MacroSyncState>

    /** 订阅若干原始序列（code → 升序日线）。[fromDay] 非 null 时只返回该日之后的数据。 */
    fun observeSeries(codes: List<String>, fromDay: Long? = null): Flow<Map<String, List<SeriesPoint>>>

    suspend fun refresh(force: Boolean = false): MacroRefreshResult
}

data class MacroSyncState(
    val refreshing: Boolean = false,
    val failedCodes: Set<String> = emptySet(),
    val lastSuccessMs: Long? = null,
)

enum class MacroRefreshOutcome {
    REFRESHED,
    PARTIAL,
    SKIPPED,
    FAILED,
}

data class MacroRefreshResult(
    val outcome: MacroRefreshOutcome,
    val failedCodes: Set<String> = emptySet(),
)
