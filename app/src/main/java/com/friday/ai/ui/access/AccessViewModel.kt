package com.friday.ai.ui.access

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.friday.ai.core.DeviceContext
import com.friday.ai.core.capabilities.AccessPlan
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.UserPreferenceEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What is allowed and what is left, from the same snapshot everything else reads. */
class AccessViewModel(private val device: DeviceContext, private val prefs: UserPreferenceDao) : ViewModel() {

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L

        /** Set once the screen has opened by itself; it never does so again. */
        const val PREF_SHOWN = "access_shown"
    }

    val steps: StateFlow<List<AccessPlan.Step>?> = device.capabilities
        .map { it?.let(AccessPlan::steps) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun refresh() {
        viewModelScope.launch { device.refresh() }
    }

    /**
     * True the first time Friday opens with something still not allowed.
     * After that the owner opens the screen from settings; she doesn't ask.
     */
    suspend fun takeFirstRun(): Boolean {
        if (prefs.get(PREF_SHOWN) == "true") return false
        prefs.set(UserPreferenceEntity(PREF_SHOWN, "true"))
        return AccessPlan.next(AccessPlan.steps(device.refresh())) != null
    }
}
