package com.trainalarm.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class AppTab(val title: String) { PLAN("Plan"), JOURNEY("Journey"), SETTINGS("Settings") }

/** The selected tab as a small reducer. The session phase can auto-select Journey, but never pulls the user off Settings. */
data class TabState(val selected: AppTab = AppTab.PLAN) {
    fun select(tab: AppTab) = copy(selected = tab)

    fun phaseChanged(phase: SessionPhase): TabState = when (phase) {
        SessionPhase.Tracking, SessionPhase.Ringing, is SessionPhase.Ended ->
            if (selected != AppTab.SETTINGS) copy(selected = AppTab.JOURNEY) else this
        SessionPhase.Selecting, SessionPhase.Confirming ->
            if (selected == AppTab.JOURNEY) copy(selected = AppTab.PLAN) else this
    }
}

/** Held by `AppEnvironment`, which lives for the whole process, so the selection survives Activity recreation. */
class NavigationModel {
    var tabs by mutableStateOf(TabState())
        private set

    fun select(tab: AppTab) { tabs = tabs.select(tab) }
    fun phaseChanged(phase: SessionPhase) { tabs = tabs.phaseChanged(phase) }

    /** The launch wiring, one call so it is testable: the phase decides first, then a scenario that opens Settings wins. */
    fun launched(phase: SessionPhase, opensSettings: Boolean) {
        phaseChanged(phase)
        if (opensSettings) select(AppTab.SETTINGS)
    }
}

/** True while a journey exists (tracking, ringing or just ended). The Plan tab then shows "Journey in progress". */
val SessionPhase.hasActiveJourney: Boolean
    get() = when (this) {
        SessionPhase.Tracking, SessionPhase.Ringing, is SessionPhase.Ended -> true
        SessionPhase.Selecting, SessionPhase.Confirming -> false
    }
