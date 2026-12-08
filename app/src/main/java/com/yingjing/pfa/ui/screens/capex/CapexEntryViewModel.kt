package com.yingjing.pfa.ui.screens.capex

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yingjing.pfa.domain.model.CapexSnapshot
import com.yingjing.pfa.domain.repository.CapexRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class CapexEntryViewModel @Inject constructor(
    repository: CapexRepository,
) : ViewModel() {
    val snapshot: StateFlow<CapexSnapshot?> = repository.observeLatest()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
