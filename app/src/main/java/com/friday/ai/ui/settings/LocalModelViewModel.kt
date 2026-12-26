package com.friday.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.ai.service.local.LocalModelStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Downloading and removing the on-device model. */
class LocalModelViewModel(private val store: LocalModelStore) : ViewModel() {

    private val _state = MutableStateFlow<LocalModelStore.State>(LocalModelStore.State.Absent)
    val state: StateFlow<LocalModelStore.State> = _state.asStateFlow()

    val enoughMemory: Boolean = store.enoughMemory()

    private var watching: Job? = null

    init {
        watch()
    }

    fun download() {
        store.download()
        watch()
    }

    fun remove() {
        watching?.cancel()
        store.remove()
        _state.value = LocalModelStore.State.Absent
    }

    private fun watch() {
        watching?.cancel()
        watching = viewModelScope.launch { store.watch().collect { _state.value = it } }
    }
}
