package com.yingjing.pfa.domain.repository

import com.yingjing.pfa.domain.model.CapexSnapshot
import com.yingjing.pfa.domain.model.SeriesPoint
import kotlinx.coroutines.flow.Flow

/** 快照更新失败分类；UI 按类别给出可操作提示。 */
enum class CapexFailure {
    NOT_CONFIGURED,
    NO_KEY,
    NO_CONSENT,
    SOURCE_FAILED,
    AI_FAILED,
    AI_INVALID,
    NO_DATA,
    DB_ERROR,
    PENDING_MISMATCH,
}

enum class CapexRefreshOutcome { REFRESHED, PARTIAL, FAILED }

data class CapexRefreshResult(
    val outcome: CapexRefreshOutcome,
    val failedCodes: Set<String> = emptySet(),
    val snapshot: CapexSnapshot? = null,
)

sealed interface CapexUpdateResult {
    data class Applied(val snapshot: CapexSnapshot) : CapexUpdateResult

    /** 预览态：尚未写库；调用 [CapexRepository.applyPending] 才提交。 */
    data class Preview(val snapshot: CapexSnapshot, val token: String) : CapexUpdateResult

    data class Failed(
        val failure: CapexFailure,
        val detail: String? = null,
        val failedCodes: Set<String> = emptySet(),
    ) : CapexUpdateResult
}

/**
 * AI 资本开支快照仓库：自动源刷新、AI 更新（全有或全无）、手动保存、撤销。
 *
 * 约束：
 * - AI/半自动更新任一步失败 → 不写快照，旧快照保留；
 * - 数值由应用计算，AI 只写四层判读；
 * - 手动值在自动/AI 更新中保留，不被覆盖。
 */
interface CapexRepository {
    fun observeLatest(): Flow<CapexSnapshot?>

    fun observeSeries(codes: List<String>, fromDay: Long?): Flow<Map<String, List<SeriesPoint>>>

    /** 只刷新自动行情；允许部分成功，并写一份 AUTO 快照。 */
    suspend fun refreshAuto(force: Boolean = true): CapexRefreshResult

    /** 抓取 + DeepSeek 判读；[preview] = true 时暂存，不写库。 */
    suspend fun updateWithAi(preview: Boolean): CapexUpdateResult

    /** 提交 [CapexRepository.updateWithAi] 的预览；[token] 防串台。 */
    suspend fun applyPending(token: String): CapexUpdateResult

    suspend fun discardPending()

    /** 手动保存：只改手动指标，保留最新自动值与 AI 判读。 */
    suspend fun saveManual(values: Map<String, Double>): CapexUpdateResult

    /** 撤销最新一份快照（仅当 [snapshotId] 就是最新时生效）。 */
    suspend fun undoLatest(snapshotId: Long): Boolean
}
