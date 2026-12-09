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

    /** 云端同步相关（只在 [CapexRepository.pullRemote] 出现）。 */
    REMOTE_NOT_CONFIGURED,
    REMOTE_INSECURE_URL,
    REMOTE_NETWORK,
    REMOTE_TIMEOUT,
    REMOTE_UNAUTHORIZED,
    REMOTE_FORBIDDEN,
    REMOTE_RATE_LIMITED,
    REMOTE_SERVER_ERROR,
    REMOTE_TOO_LARGE,
    REMOTE_BAD_PAYLOAD,
    REMOTE_NO_SNAPSHOT,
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

/** [CapexRepository.pullRemote] 的结果：可能是新快照、也可能「云端没有更新的快照」。 */
sealed interface CapexSyncResult {
    /** 拉到了更新的快照并已落库。 */
    data class Synced(val snapshot: CapexSnapshot) : CapexSyncResult

    /** 304 或 `generatedAt` 未前进：不写库，本地快照保持不变。 */
    data object NoNewSnapshot : CapexSyncResult

    data class Failed(val failure: CapexFailure, val detail: String? = null) : CapexSyncResult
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

    /**
     * 手动保存：只改手动指标，保留最新自动值与 AI 判读。
     *
     * 值为 `null` 表示**清除**该指标的手动值（录入框留空即走这条路），
     * 清除后下一次 [pullRemote] 就能用云端数据补上；非手动来源的值不会被清除。
     */
    suspend fun saveManual(values: Map<String, Double?>): CapexUpdateResult

    /** 撤销最新一份快照（仅当 [snapshotId] 就是最新时生效）。 */
    suspend fun undoLatest(snapshotId: Long): Boolean

    /**
     * 从自建云端服务拉取最新快照并合并落库。
     *
     * 合并规则（顺序即优先级）：
     * 1. 本地 `method == "manual"` 的指标永远保留，远端同 code 忽略；
     * 2. 远端带来的指标替换旧值，标记 `method = "remote"`；
     * 3. 远端没有的 code 保留旧值（keep-last-good）；
     * 4. layers / aiModel / aiUpdatedAt 仅当远端 `ai.updatedAt` 严格新于本地才替换；
     * 5. 失败一律不写库，本地快照保持不变。
     *
     * 只发 GET，不上传任何本地数据（持仓、手动值、身份信息都不外发）。
     */
    suspend fun pullRemote(): CapexSyncResult
}
