package com.yingjing.pfa.ui.screens.capex

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yingjing.pfa.data.capex.CapexSettingsStore
import com.yingjing.pfa.domain.model.CapexSeriesCodes
import com.yingjing.pfa.domain.model.CapexSnapshot
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.CapexFailure
import com.yingjing.pfa.domain.repository.CapexRefreshOutcome
import com.yingjing.pfa.domain.repository.CapexRepository
import com.yingjing.pfa.domain.repository.CapexSyncResult
import com.yingjing.pfa.domain.repository.CapexUpdateResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** 一次性提示（Snackbar）；UI 消费后调 [CapexViewModel.clearNotice]。 */
sealed interface CapexNotice {
    data class Refreshed(val partial: Boolean, val failedCodes: Set<String>) : CapexNotice
    data object Updated : CapexNotice
    data object Saved : CapexNotice
    data object Undone : CapexNotice
    data object Synced : CapexNotice
    data object SyncNoUpdate : CapexNotice
    data class Failed(
        val failure: CapexFailure,
        val failedCodes: Set<String> = emptySet(),
        val detail: String? = null,
    ) : CapexNotice
}

data class CapexUiState(
    val loaded: Boolean = false,
    val snapshot: CapexSnapshot? = null,
    val series: Map<String, List<SeriesPoint>> = emptyMap(),
    val refreshing: Boolean = false,
    val updatingAi: Boolean = false,
    val syncing: Boolean = false,
    val preview: CapexSnapshot? = null,
    val previewToken: String? = null,
    val previewBeforeApply: Boolean = false,
    val syncServerUrl: String = "",
    val syncTokenSet: Boolean = false,
    val lastSyncAt: Long? = null,
    val notice: CapexNotice? = null,
) {
    /**
     * 云端同步已配好：此时本地「刷新行情」与「AI 更新快照」会抓手机网络、
     * 调本地 DeepSeek，并与云端结果互相覆盖，因此一并隐藏，只留同步与手动录入。
     */
    val cloudConfigured: Boolean get() = syncServerUrl.isNotBlank() && syncTokenSet
}

@HiltViewModel
class CapexViewModel @Inject constructor(
    private val repository: CapexRepository,
    private val settingsStore: CapexSettingsStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CapexUiState())
    val uiState: StateFlow<CapexUiState> = _uiState.asStateFlow()

    init {
        val fromDay = LocalDate.now().minusYears(3).toEpochDay()
        viewModelScope.launch {
            combine(
                repository.observeLatest(),
                repository.observeSeries(
                    listOf(CapexSeriesCodes.DGS10, CapexSeriesCodes.BAA10Y),
                    fromDay,
                ),
                settingsStore.previewBeforeApply,
            ) { snapshot, series, preview ->
                Triple(snapshot, series, preview)
            }.collect { (snapshot, series, preview) ->
                _uiState.update {
                    it.copy(
                        loaded = true,
                        snapshot = snapshot,
                        series = series,
                        previewBeforeApply = preview,
                    )
                }
            }
        }
        viewModelScope.launch {
            settingsStore.syncState.collect { sync ->
                val tokenSet = try {
                    !settingsStore.syncToken().isNullOrBlank()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                _uiState.update {
                    it.copy(
                        syncServerUrl = sync.serverUrl,
                        lastSyncAt = sync.lastSyncAt,
                        syncTokenSet = tokenSet,
                    )
                }
            }
        }
    }

    /** 页面打开时：已配置且距上次同步超过 6 小时，自动拉一次。 */
    fun onScreenOpened() {
        val s = _uiState.value
        if (!s.loaded || s.syncing) return
        if (s.syncServerUrl.isBlank() || !s.syncTokenSet) return
        val last = s.lastSyncAt ?: 0L
        if (System.currentTimeMillis() - last < AUTO_SYNC_INTERVAL_MS) return
        syncNow()
    }

    /** 手动/自动拉取云端快照；失败保留本地快照。 */
    fun syncNow() {
        val s = _uiState.value
        if (s.syncing) return
        _uiState.update { it.copy(syncing = true, notice = null) }
        viewModelScope.launch {
            runCatching { repository.pullRemote() }
                .onSuccess { result ->
                    val notice = when (result) {
                        is CapexSyncResult.Synced -> CapexNotice.Synced
                        CapexSyncResult.NoNewSnapshot -> CapexNotice.SyncNoUpdate
                        is CapexSyncResult.Failed -> CapexNotice.Failed(result.failure, detail = result.detail)
                    }
                    _uiState.update { it.copy(syncing = false, notice = notice) }
                }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _uiState.update {
                        it.copy(
                            syncing = false,
                            notice = CapexNotice.Failed(CapexFailure.REMOTE_NETWORK, detail = e.javaClass.simpleName),
                        )
                    }
                }
        }
    }

    fun setServerUrl(url: String) {
        viewModelScope.launch { settingsStore.setServerUrl(url) }
    }

    fun setSyncToken(token: String) {
        viewModelScope.launch {
            settingsStore.setSyncToken(token)
            _uiState.update { it.copy(syncTokenSet = token.isNotBlank()) }
        }
    }

    /** 只刷新自动行情；失败时保留旧快照。 */
    fun refreshAuto() {
        val s = _uiState.value
        if (s.refreshing || s.updatingAi) return
        _uiState.update { it.copy(refreshing = true, notice = null) }
        viewModelScope.launch {
            runCatching { repository.refreshAuto() }
                .onSuccess { result ->
                    val notice = when (result.outcome) {
                        CapexRefreshOutcome.FAILED -> CapexNotice.Failed(CapexFailure.NO_DATA)
                        else -> CapexNotice.Refreshed(
                            partial = result.outcome == CapexRefreshOutcome.PARTIAL,
                            failedCodes = result.failedCodes,
                        )
                    }
                    _uiState.update { it.copy(refreshing = false, notice = notice) }
                }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _uiState.update {
                        it.copy(
                            refreshing = false,
                            notice = CapexNotice.Failed(CapexFailure.DB_ERROR, detail = e.javaClass.simpleName),
                        )
                    }
                }
        }
    }

    /** AI 更新：预览开关打开时先暂存，等用户点「应用」。 */
    fun updateWithAi() {
        val s = _uiState.value
        if (s.refreshing || s.updatingAi) return
        val preview = s.previewBeforeApply
        _uiState.update { it.copy(updatingAi = true, notice = null, preview = null, previewToken = null) }
        viewModelScope.launch {
            runCatching { repository.updateWithAi(preview) }
                .onSuccess { result ->
                    when (result) {
                        is CapexUpdateResult.Applied -> _uiState.update {
                            it.copy(updatingAi = false, notice = CapexNotice.Updated)
                        }
                        is CapexUpdateResult.Preview -> _uiState.update {
                            it.copy(
                                updatingAi = false,
                                preview = result.snapshot,
                                previewToken = result.token,
                            )
                        }
                        is CapexUpdateResult.Failed -> _uiState.update {
                            it.copy(
                                updatingAi = false,
                                notice = CapexNotice.Failed(result.failure, result.failedCodes, result.detail),
                            )
                        }
                    }
                }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _uiState.update {
                        it.copy(
                            updatingAi = false,
                            notice = CapexNotice.Failed(CapexFailure.AI_FAILED, detail = e.javaClass.simpleName),
                        )
                    }
                }
        }
    }

    fun applyPreview() {
        val token = _uiState.value.previewToken ?: return
        _uiState.update { it.copy(updatingAi = true) }
        viewModelScope.launch {
            runCatching { repository.applyPending(token) }
                .onSuccess { result ->
                    when (result) {
                        is CapexUpdateResult.Applied -> _uiState.update {
                            it.copy(
                                updatingAi = false,
                                preview = null,
                                previewToken = null,
                                notice = CapexNotice.Updated,
                            )
                        }
                        is CapexUpdateResult.Failed -> _uiState.update {
                            it.copy(
                                updatingAi = false,
                                preview = null,
                                previewToken = null,
                                notice = CapexNotice.Failed(result.failure, result.failedCodes, result.detail),
                            )
                        }
                        is CapexUpdateResult.Preview -> Unit
                    }
                }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _uiState.update {
                        it.copy(
                            updatingAi = false,
                            preview = null,
                            previewToken = null,
                            notice = CapexNotice.Failed(CapexFailure.DB_ERROR, detail = e.javaClass.simpleName),
                        )
                    }
                }
        }
    }

    fun discardPreview() {
        _uiState.update { it.copy(preview = null, previewToken = null) }
        viewModelScope.launch { repository.discardPending() }
    }

    fun saveManual(values: Map<String, Double?>) {
        if (values.isEmpty()) return
        _uiState.update { it.copy(notice = null) }
        viewModelScope.launch {
            runCatching { repository.saveManual(values) }
                .onSuccess { result ->
                    val notice = when (result) {
                        is CapexUpdateResult.Applied -> CapexNotice.Saved
                        is CapexUpdateResult.Failed -> CapexNotice.Failed(
                            result.failure,
                            result.failedCodes,
                            result.detail,
                        )
                        is CapexUpdateResult.Preview -> null
                    }
                    _uiState.update { it.copy(notice = notice) }
                }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    _uiState.update { it.copy(notice = CapexNotice.Failed(CapexFailure.DB_ERROR, detail = e.javaClass.simpleName)) }
                }
        }
    }

    fun undoLatest() {
        val snapshot = _uiState.value.snapshot ?: return
        viewModelScope.launch {
            val ok = try {
                repository.undoLatest(snapshot.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            _uiState.update {
                it.copy(notice = if (ok) CapexNotice.Undone else CapexNotice.Failed(CapexFailure.DB_ERROR))
            }
        }
    }

    fun setPreviewBeforeApply(value: Boolean) {
        viewModelScope.launch { settingsStore.setPreviewBeforeApply(value) }
    }

    fun clearNotice() {
        _uiState.update { it.copy(notice = null) }
    }

    private companion object {
        /** 打开页面时距上次同步超过 6 小时才自动拉取。 */
        const val AUTO_SYNC_INTERVAL_MS = 6L * 60 * 60 * 1000
    }
}
