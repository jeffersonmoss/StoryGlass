package com.storyglass.narration.ui.theme

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ThemeModeState(
    val mode: ThemeMode,
    val saving: Boolean = false,
    val errorMessage: String? = null
)

class ThemeModeController(
    private val persistence: ThemeModePersistence,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _state = MutableStateFlow(ThemeModeState(persistence.read()))
    val state: StateFlow<ThemeModeState> = _state.asStateFlow()

    fun select(mode: ThemeMode) {
        val previous = _state.value
        if (previous.saving || previous.mode == mode) return
        _state.value = ThemeModeState(mode = mode, saving = true)
        scope.launch(ioDispatcher) {
            _state.value = if (persistence.write(mode)) ThemeModeState(mode)
            else ThemeModeState(previous.mode, errorMessage = SAVE_ERROR)
        }
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
    }

    companion object { const val SAVE_ERROR = "Theme change could not be saved. Previous theme restored." }
}
