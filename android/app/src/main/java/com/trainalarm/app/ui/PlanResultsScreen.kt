package com.trainalarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.PlanState
import com.trainalarm.app.SessionModel
import com.trainalarm.app.StateCard
import com.trainalarm.app.TimeText
import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.planning.PlannedJourney
import com.trainalarm.app.theme.LocalColors
import java.time.Instant
import kotlinx.coroutines.launch

/** The result of a search: option rows with Earlier and Later, or the empty, error and busy cards. */
@Composable
fun PlanResultsScreen(model: SessionModel) {
    val c = LocalColors.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (val state = model.planState) {
            PlanState.Idle -> {}
            PlanState.Loading -> Box(Modifier.fillMaxWidth().padding(top = 12.dp), Alignment.Center) { CircularProgressIndicator(color = c.accent) }
            is PlanState.Loaded -> {
                Text(PlanText.SCHEDULED_TIMES, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = c.muted)
                if (state.earlier != null && state.journeys.isNotEmpty()) {
                    BigButton(PlanText.BUTTON_EARLIER, { scope.launch { model.loadMorePlans(earlier = true) } }, style = ButtonStyle.GHOST,
                        enabled = !model.isPagingPlans, description = PlanText.A11Y_EARLIER)
                }
                state.journeys.forEach { journey -> PlanOptionRow(journey) { model.selectJourney(journey) } }
                if (state.later != null && state.journeys.isNotEmpty()) {
                    BigButton(PlanText.BUTTON_LATER, { scope.launch { model.loadMorePlans(earlier = false) } }, style = ButtonStyle.GHOST,
                        enabled = !model.isPagingPlans, description = PlanText.A11Y_LATER)
                }
                LiveButton(model)
            }
            PlanState.Empty -> {
                StateCardView(StateCard(StateCard.Tone.PLAIN, PlanText.NO_JOURNEYS_TITLE,
                    PlanText.emptyMessage(PlanText.exceedsHorizon(model.planWhen, Instant.now()))))
                LiveButton(model)
            }
            is PlanState.Failed -> {
                StateCardView(StateCard(StateCard.Tone.ERROR, PlanText.COULD_NOT_PLAN_TITLE, state.message))
                RetryButton(model)
                LiveButton(model)
            }
            PlanState.RateLimited -> {
                StateCardView(StateCard(StateCard.Tone.WARN, PlanText.PLANNER_BUSY_TITLE, PlanText.PLANNER_BUSY_DETAIL))
                RetryButton(model)
                LiveButton(model)
            }
        }
    }
}

@Composable
private fun RetryButton(model: SessionModel) {
    val scope = rememberCoroutineScope()
    BigButton(PlanText.BUTTON_TRY_AGAIN, { scope.launch { model.searchPlans() } }, style = ButtonStyle.GHOST, enabled = model.canSearchPlans)
}

@Composable
private fun LiveButton(model: SessionModel) {
    val scope = rememberCoroutineScope()
    BigButton(PlanText.LIVE_INSTEAD, { scope.launch { model.showLiveDepartures() } }, style = ButtonStyle.GHOST)
}

@Composable
private fun PlanOptionRow(journey: PlannedJourney, onClick: () -> Unit) {
    val c = LocalColors.current
    val stacked = isLargeText()
    val facts: @Composable (Alignment.Horizontal) -> Unit = { align ->
        Column(horizontalAlignment = align, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(PlanText.durationLabel(journey.durationMinutes), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.text)
            Pill(PlanText.changesLabel(journey.changes))
        }
    }
    val times: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (stacked) {
                Text(PlanText.clock(journey.departure), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.head)
                Text("to", fontSize = 13.sp, color = c.muted)
                Text(PlanText.clock(journey.arrival), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.head)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    Text(PlanText.clock(journey.departure), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.head)
                    Text("to", fontSize = 13.sp, color = c.muted)
                    Text(PlanText.clock(journey.arrival), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.head)
                }
            }
            TimeText.dateLabel(journey.departure, Instant.now())?.let { Text(it, fontSize = 11.sp, color = c.muted) }
            Text(PlanText.operatorsLabel(journey.trainLegs.map { it.operatorName }), fontSize = 13.sp, color = c.muted)
        }
    }
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface)
            .clickable(role = Role.Button, onClickLabel = PlanText.A11Y_OPTION_HINT, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = PlanText.journeySummary(journey) }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { times(); facts(Alignment.Start) }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { times() }
                facts(Alignment.End)
            }
        }
    }
}
