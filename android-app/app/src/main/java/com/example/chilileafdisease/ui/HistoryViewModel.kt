package com.example.chilileafdisease.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chilileafdisease.domain.HistoryRecord
import com.example.chilileafdisease.domain.HistoryStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface HistoryUiState {
    data class Ready(
        val records: List<HistoryRecord> = emptyList(),
        val thumbnails: Map<String, Bitmap> = emptyMap(),
        val expandedKeys: Set<String> = emptySet(),
        val showClearConfirmation: Boolean = false,
        val statusMessage: String? = null
    ) : HistoryUiState
}

@HiltViewModel
class HistoryViewModel @Inject constructor(
    private val historyStore: HistoryStore
) : ViewModel() {

    private val _uiState = MutableStateFlow<HistoryUiState>(HistoryUiState.Ready())
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()

    init {
        refreshHistory()
    }

    fun refreshHistory() {
        viewModelScope.launch {
            val loaded = historyStore.getHistory()
            val thumbs = buildMap {
                for (record in loaded) {
                    if (record.photoFileName.isNotBlank()) {
                        historyStore.loadPhotoThumbnail(record.photoFileName)?.let { bmp ->
                            put(record.photoFileName, bmp)
                        }
                    }
                }
            }
            val current = _uiState.value as HistoryUiState.Ready
            _uiState.value = current.copy(records = loaded, thumbnails = thumbs)
        }
    }

    fun toggleExpanded(recordKey: String) {
        val current = _uiState.value as HistoryUiState.Ready
        val updated = if (recordKey in current.expandedKeys) {
            current.expandedKeys - recordKey
        } else {
            current.expandedKeys + recordKey
        }
        _uiState.value = current.copy(expandedKeys = updated)
    }

    fun requestClearConfirmation() {
        val current = _uiState.value as HistoryUiState.Ready
        _uiState.value = current.copy(showClearConfirmation = true)
    }

    fun dismissClearConfirmation() {
        val current = _uiState.value as HistoryUiState.Ready
        _uiState.value = current.copy(showClearConfirmation = false)
    }

    fun confirmClearHistory() {
        viewModelScope.launch {
            val cleared = historyStore.clearHistory()
            val message = if (cleared) {
                "Riwayat berhasil dihapus"
            } else {
                "Gagal menghapus riwayat"
            }
            _uiState.value = HistoryUiState.Ready(
                records = historyStore.getHistory(),
                thumbnails = emptyMap(),
                expandedKeys = emptySet(),
                showClearConfirmation = false,
                statusMessage = message
            )
        }
    }

    fun clearStatusMessage() {
        val current = _uiState.value as HistoryUiState.Ready
        if (current.statusMessage != null) {
            _uiState.value = current.copy(statusMessage = null)
        }
    }
}
