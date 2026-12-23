package com.example.chilileafdisease.ui

import androidx.lifecycle.ViewModel
import com.example.chilileafdisease.domain.DiseaseGuideItem
import com.example.chilileafdisease.domain.TreatmentAdvisor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

sealed interface GuideUiState {
    data class Ready(
        val guides: List<DiseaseGuideItem>
    ) : GuideUiState
}

@HiltViewModel
class GuideViewModel @Inject constructor() : ViewModel() {

    private val _uiState = MutableStateFlow<GuideUiState>(
        GuideUiState.Ready(guides = TreatmentAdvisor.getDiseaseGuides())
    )
    val uiState: StateFlow<GuideUiState> = _uiState.asStateFlow()
}
