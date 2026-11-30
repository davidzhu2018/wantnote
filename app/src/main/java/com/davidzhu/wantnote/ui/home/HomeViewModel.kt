package com.davidzhu.wantnote.ui.home

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 主页筛选维度：全部 / 置顶 / 星标 / 未分配 / 按卡片盒 / 按标签。 */
sealed interface HomeFilter {
    data object All : HomeFilter
    data object Pinned : HomeFilter
    data object Starred : HomeFilter
    data object Unassigned : HomeFilter
    data object WithImages : HomeFilter
    data object WithAudio : HomeFilter
    data object WithVideos : HomeFilter
    data class ByBox(val boxId: String) : HomeFilter
    data class ByTag(val tagId: String) : HomeFilter
}

/** 0.23.0（P0 架构）：主页状态 ViewModel，旋转屏幕/配置变更后不丢失筛选条件与多选状态。 */
data class HomeUiState(
    val filter: HomeFilter = HomeFilter.All,
    val multiSelectMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
)

class HomeViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    fun setFilter(filter: HomeFilter) {
        _uiState.update { it.copy(filter = filter) }
    }

    fun enterMultiSelect(initialNoteId: String) {
        _uiState.update { it.copy(multiSelectMode = true, selectedIds = setOf(initialNoteId)) }
    }

    fun exitMultiSelect() {
        _uiState.update { it.copy(multiSelectMode = false, selectedIds = emptySet()) }
    }

    fun toggleSelect(noteId: String) {
        _uiState.update { state ->
            val next = if (noteId in state.selectedIds) state.selectedIds - noteId else state.selectedIds + noteId
            state.copy(selectedIds = next)
        }
    }

    fun selectAll(visibleIds: Collection<String>) {
        _uiState.update { it.copy(selectedIds = visibleIds.toSet()) }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedIds = emptySet()) }
    }

    fun invertSelection(visibleIds: Collection<String>) {
        val visibleSet = visibleIds.toSet()
        _uiState.update { state -> state.copy(selectedIds = visibleSet - state.selectedIds) }
    }
}
