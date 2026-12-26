package com.friday.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.ai.core.proactive.SuggestionKind
import com.friday.ai.service.proactive.ProactiveLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Which things Friday may bring up herself. */
class InitiativeViewModel(private val log: ProactiveLog) : ViewModel() {

    data class State(val enabled: Boolean = true, val off: Set<SuggestionKind> = emptySet())

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch { _state.value = State(log.enabled(), log.off()) }
    }

    fun enable(on: Boolean) = change { log.enable(on) }

    fun allow(kind: SuggestionKind, on: Boolean) = change { log.mute(kind, muted = !on) }

    private fun change(write: suspend () -> Unit) {
        viewModelScope.launch {
            write()
            _state.value = State(log.enabled(), log.off())
        }
    }
}
