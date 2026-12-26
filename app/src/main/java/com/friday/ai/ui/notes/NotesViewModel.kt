package com.friday.ai.ui.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.ai.core.WordMatch
import com.friday.ai.data.local.entity.NoteEntity
import com.friday.ai.service.NoteStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Notes screen: the same notes a spoken "какие у меня заметки" reads. */
class NotesViewModel(private val store: NoteStore) : ViewModel() {

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** Null until the first read. Typing narrows as you go, so a half-typed word counts too. */
    val notes: StateFlow<List<NoteEntity>?> = combine(store.observe(), _query) { all, typed ->
        if (typed.isBlank()) all
        else all.filter { it.text.contains(typed.trim(), ignoreCase = true) || WordMatch.score(typed, it.text) == 1.0 }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun search(text: String) {
        _query.value = text
    }

    fun delete(note: NoteEntity) {
        viewModelScope.launch { store.delete(note) }
    }
}
