package com.example.chilileafdisease.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chilileafdisease.domain.HistoryStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface HomeUiState {
    data class Ready(
        val headline: String = "Rawat Cabai,\nPanen Lebih Hebat.",
        val subtitle: String = "Kenali kondisi daun cabai menggunakan Machine Learning secara langsung di perangkat Anda tanpa perlu internet.",
        val savedHistoryCount: Int = 0
    ) : HomeUiState
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val historyStore: HistoryStore
) : ViewModel() {

    private val _uiState = MutableStateFlow<HomeUiState>(HomeUiState.Ready())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        refreshSummary()
    }

    fun refreshSummary() {
        viewModelScope.launch {
            val count = historyStore.getHistory().size
            _uiState.value = HomeUiState.Ready(savedHistoryCount = count)
        }
    }
}
