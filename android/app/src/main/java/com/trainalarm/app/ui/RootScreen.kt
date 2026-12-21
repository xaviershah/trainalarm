package com.trainalarm.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.trainalarm.app.AppEnvironment
import com.trainalarm.app.AppTab
import com.trainalarm.app.SessionPhase
import com.trainalarm.app.alarm.AlarmService
import com.trainalarm.app.hasActiveJourney
import com.trainalarm.app.theme.LocalColors
import com.trainalarm.app.theme.TrainAlarmTheme
import kotlinx.coroutines.launch

@Composable
fun RootScreen(environment: AppEnvironment) {
    val choice by environment.settings.theme.collectAsState()
    TrainAlarmTheme(choice) {
        val ringScope = rememberCoroutineScope()
        val ringContext = LocalContext.current
        val c = LocalColors.current
        val navigation = environment.navigation
        val phase = environment.model.phase
        LaunchedEffect(Unit) {
            environment.applyScenario?.invoke()
            navigation.launched(environment.model.phase, environment.opensSettings)
        }
        LaunchedEffect(phase) { navigation.phaseChanged(phase) }
        val tab = navigation.tabs.selected
        BackHandler(enabled = tab != AppTab.PLAN && phase != SessionPhase.Ringing) { navigation.select(AppTab.PLAN) }
        // Android 15 draws edge to edge, so keep everything below the status bar (the tab bar handles its own bottom inset).
        Box(Modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.statusBars)) {
            if (phase == SessionPhase.Ringing) {
                RingingScreen(environment.model.to?.name.orEmpty(), environment.model.display.eta) {   // full screen, no tab bar
                    ringContext.startService(AlarmService.stopIntent(ringContext))   // silence first
                    ringScope.launch { environment.model.imOff() }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            AppTab.PLAN ->
                                if (phase.hasActiveJourney) JourneyRunningScreen { navigation.select(AppTab.JOURNEY) }
                                else if (environment.model.hasPlanner) PlanHomeScreen(environment.model, environment.isDemo)
                                else HomeScreen(environment.model, environment.liveDataSetUp, environment.isDemo)
                            AppTab.JOURNEY -> when (phase) {
                                SessionPhase.Tracking -> TrackingScreen(environment.model)
                                is SessionPhase.Ended -> EndedScreen(environment.model, phase.reason)
                                else -> NoJourneyScreen { navigation.select(AppTab.PLAN) }
                            }
                            AppTab.SETTINGS -> SettingsScreen(environment.model, environment.settings)
                        }
                    }
                    AppTabBar(tab) { navigation.select(it) }
                }
            }
        }
    }
}
