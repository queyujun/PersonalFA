package com.yingjing.pfa.ui.screens.market

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yingjing.pfa.domain.model.MacroIndicatorId
import com.yingjing.pfa.domain.model.SeriesPoint
import com.yingjing.pfa.domain.repository.MacroRefreshResult
import com.yingjing.pfa.domain.repository.MarketMacroRepository
import com.yingjing.pfa.domain.repository.MarketSentimentRepository
import com.yingjing.pfa.domain.usecase.MacroDetailContent
import com.yingjing.pfa.domain.usecase.MacroRange
import com.yingjing.pfa.domain.usecase.MacroStats
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MacroDetailUi(
    val id: MacroIndicatorId? = null,
    val content: MacroDetailContent? = null,
    val range: MacroRange = MacroRange.DEFAULT,
    val refreshing: Boolean = false,
    val stale: Boolean = false,
    val loaded: Boolean = false,
)

/** 单个宏观指标详情：默认 5 年区间，可切 1 年 / 全部；分项（铜金、粮食）随区间归一化。 */
@HiltViewModel
class MacroDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: MarketMacroRepository,
    private val sentimentRepository: MarketSentimentRepository,
) : ViewModel() {

    private val id: MacroIndicatorId? = MacroIndicatorId.fromCode(savedStateHandle.get<String>(ARG_ID))
    private val range = MutableStateFlow(MacroRange.DEFAULT)

    private val _refreshEvents = MutableSharedFlow<MacroRefreshResult>(extraBufferCapacity = 1)
    val refreshEvents: SharedFlow<MacroRefreshResult> = _refreshEvents.asSharedFlow()

    val uiState: StateFlow<MacroDetailUi> = if (id == null) {
        MutableStateFlow(MacroDetailUi(loaded = true)).asStateFlow()
    } else {
        combine(
            repository.observeSeries(id.inputCodes),
            repository.syncState,
            range,
        ) { raw: Map<String, List<SeriesPoint>>, sync, r ->
            MacroDetailUi(
                id = id,
                content = MacroStats.detail(id, raw, r),
                range = r,
                refreshing = sync.refreshing,
                stale = id.inputCodes.any { it in sync.failedCodes },
                loaded = true,
            )
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MacroDetailUi(id = id))
    }

    fun selectRange(value: MacroRange) {
        range.value = value
    }

    fun refreshIfStale() {
        viewModelScope.launch { repository.refresh(force = false) }
        // 期限结构需要 VIX、趋势需要 SPX/BTC，这些由恐慌仓库抓取（共用同一张表）。
        viewModelScope.launch { sentimentRepository.refresh(force = false) }
    }

    fun refreshNow() {
        viewModelScope.launch {
            val macro = repository.refresh(force = true)
            sentimentRepository.refresh(force = true)
            _refreshEvents.emit(macro)
        }
    }

    companion object {
        const val ARG_ID = "id"
    }
}
