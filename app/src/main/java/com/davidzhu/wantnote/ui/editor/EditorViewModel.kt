package com.davidzhu.wantnote.ui.editor

import androidx.lifecycle.ViewModel
import com.davidzhu.wantnote.data.EditorMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 0.23.0（P0 架构）：编辑器状态 ViewModel，跨旋转/配置变更保留编辑模式与运行状态。 */
data class EditorUiState(
    val mode: EditorMode = EditorMode.WYSIWYG,
    val aiRunning: Boolean = false,
    val showLocationPicker: Boolean = false,
)

class EditorViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private var modeInitialized = false

    fun initModeIfNeeded(initial: EditorMode) {
        if (!modeInitialized) {
            modeInitialized = true
            _uiState.update { it.copy(mode = initial) }
        }
    }

    fun setMode(mode: EditorMode) {
        _uiState.update { it.copy(mode = mode) }
    }

    fun setAiRunning(running: Boolean) {
        _uiState.update { it.copy(aiRunning = running) }
    }

    fun setShowLocationPicker(show: Boolean) {
        _uiState.update { it.copy(showLocationPicker = show) }
    }
}
