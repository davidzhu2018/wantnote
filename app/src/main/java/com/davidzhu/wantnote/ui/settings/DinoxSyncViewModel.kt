package com.davidzhu.wantnote.ui.settings

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 0.23.0（P0 架构）：Dinox 生态互联页面 ViewModel，管理导入进度与同步状态。 */
data class DinoxSyncUiState(
    val busy: Boolean = false,
    val importingFromDinox: Boolean = false,
    val importDone: Int = 0,
    val importTotal: Int = 0,
    val importStage: String = "",
    val lastError: String? = null,
)

class DinoxSyncViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(DinoxSyncUiState())
    val uiState: StateFlow<DinoxSyncUiState> = _uiState.asStateFlow()

    fun setBusy(busy: Boolean) {
        _uiState.update { it.copy(busy = busy) }
    }

    fun setError(error: String?) {
        _uiState.update { it.copy(lastError = error) }
    }

    fun beginImport() {
        _uiState.update {
            it.copy(
                busy = true,
                importingFromDinox = true,
                importDone = 0,
                importTotal = 0,
                importStage = "正在连接 Dinox…",
                lastError = null,
            )
        }
    }

    fun updateImportProgress(done: Int, total: Int, stage: String) {
        _uiState.update {
            it.copy(importDone = done, importTotal = total, importStage = stage)
        }
    }

    fun finishImport(error: String? = null) {
        _uiState.update {
            it.copy(
                busy = false,
                importingFromDinox = false,
                importStage = "",
                lastError = error ?: it.lastError,
            )
        }
    }
}
