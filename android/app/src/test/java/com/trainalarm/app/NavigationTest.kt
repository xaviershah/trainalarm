package com.trainalarm.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {
    private fun TabState.after(vararg phases: SessionPhase) = phases.fold(this) { t, p -> t.phaseChanged(p) }

    @Test fun startsOnPlan() = assertEquals(AppTab.PLAN, TabState().selected)

    @Test fun trackingSelectsJourney() =
        assertEquals(AppTab.JOURNEY, TabState().phaseChanged(SessionPhase.Tracking).selected)

    @Test fun ringingAndEndedSelectJourney() {
        assertEquals(AppTab.JOURNEY, TabState().phaseChanged(SessionPhase.Ringing).selected)
        assertEquals(AppTab.JOURNEY, TabState().phaseChanged(SessionPhase.Ended(EndReason.ARRIVED)).selected)
        assertEquals(AppTab.JOURNEY, TabState().phaseChanged(SessionPhase.Ended(EndReason.IM_OFF)).selected)
    }

    @Test fun aJourneyStartingDoesNotPullTheUserOffSettings() {
        val t = TabState().select(AppTab.SETTINGS).phaseChanged(SessionPhase.Tracking)
        assertEquals(AppTab.SETTINGS, t.selected)
    }

    @Test fun leavingSettingsGoesToThePressedTab() {
        var t = TabState().select(AppTab.SETTINGS).phaseChanged(SessionPhase.Tracking)
        t = t.select(AppTab.PLAN); assertEquals(AppTab.PLAN, t.selected)
        t = t.select(AppTab.SETTINGS).select(AppTab.JOURNEY); assertEquals(AppTab.JOURNEY, t.selected)
    }

    @Test fun returningHomeFromJourneyGoesToPlan() {
        val t = TabState().after(SessionPhase.Tracking, SessionPhase.Ended(EndReason.ARRIVED), SessionPhase.Selecting)
        assertEquals(AppTab.PLAN, t.selected)
    }

    @Test fun noJourneyPhasesLeavePlanAndSettingsAlone() {
        var t = TabState().select(AppTab.SETTINGS).after(SessionPhase.Selecting, SessionPhase.Confirming)
        assertEquals(AppTab.SETTINGS, t.selected)
        t = t.select(AppTab.PLAN).phaseChanged(SessionPhase.Confirming)
        assertEquals(AppTab.PLAN, t.selected)
    }

    @Test fun userCanSwitchToPlanWhileTracking() {
        val t = TabState().phaseChanged(SessionPhase.Tracking).select(AppTab.PLAN)
        assertEquals(AppTab.PLAN, t.selected)
    }

    @Test fun onlyTrackingRingingAndEndedHaveAnActiveJourney() {
        assertFalse(SessionPhase.Selecting.hasActiveJourney)
        assertFalse(SessionPhase.Confirming.hasActiveJourney)
        assertTrue(SessionPhase.Tracking.hasActiveJourney)
        assertTrue(SessionPhase.Ringing.hasActiveJourney)
        assertTrue(SessionPhase.Ended(EndReason.ARRIVED).hasActiveJourney)
    }

    @Test fun launchedOnATrackingPhaseGoesToJourneyWithoutSettingsRequested() {
        val n = NavigationModel(); n.launched(SessionPhase.Tracking, opensSettings = false)
        assertEquals(AppTab.JOURNEY, n.tabs.selected)
    }

    @Test fun launchedWithOpensSettingsEndsOnSettings() {
        val n = NavigationModel(); n.launched(SessionPhase.Selecting, opensSettings = true)
        assertEquals(AppTab.SETTINGS, n.tabs.selected)
    }

    @Test fun tabTitlesAreFixed() =
        assertEquals(listOf("Plan", "Journey", "Settings"), listOf(AppTab.PLAN, AppTab.JOURNEY, AppTab.SETTINGS).map { it.title })
}
