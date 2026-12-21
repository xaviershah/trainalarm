package com.trainalarm.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.SessionModel
import com.trainalarm.app.StateCard
import com.trainalarm.app.TimeText
import com.trainalarm.app.planning.LondonTime
import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.planning.PlannedJourney
import com.trainalarm.app.planning.PlannedLeg
import com.trainalarm.app.theme.Anton
import com.trainalarm.app.theme.LocalColors
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.launch

/** Whether the Track button of one train leg can be used right now. Pure, so it is tested without drawing. */
sealed class TrackAvailability {
    data object Ready : TrackAvailability()
    data class NotToday(val dayLabel: String) : TrackAvailability()
    data class CoolingDown(val seconds: Int) : TrackAvailability()
    data object Busy : TrackAvailability()

    val isEnabled: Boolean get() = this == Ready

    /** The line under a disabled button; null when it is usable. */
    val caption: String?
        get() = when (this) {
            Ready -> null
            Busy -> PlanText.FINDING_TRAIN
            is NotToday -> PlanText.notTodayCaption(dayLabel)
            is CoolingDown -> PlanText.retryIn(seconds)
        }

    companion object {
        /** Another day wins over a cooldown; a cooldown that ends exactly now is over. */
        fun of(leg: PlannedLeg.Train, now: Instant, blockedUntil: Instant?, canTrack: Boolean): TrackAvailability {
            if (!LondonTime.sameDay(leg.departure, now)) return NotToday(TimeText.dateLabel(leg.departure, now) ?: "")
            if (blockedUntil != null && blockedUntil.isAfter(now)) {
                return CoolingDown(ceil((blockedUntil.toEpochMilli() - now.toEpochMilli()) / 1000.0).toInt())
            }
            return if (canTrack) Ready else Busy
        }
    }
}

/** One journey option in full: each train with a Track button, each change as a row, and Save for later. */
@Composable
fun JourneyDetailScreen(model: SessionModel, journey: PlannedJourney) {
    val c = LocalColors.current
    val now = rememberTickingNow()
    // System back returns to the results (selectJourney(null)) instead of leaving the app.
    BackHandler(enabled = model.selectedJourney != null) { model.selectJourney(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.tapTarget().clickable(role = Role.Button) { model.selectJourney(null) }.semantics { contentDescription = PlanText.A11Y_BACK },
            contentAlignment = Alignment.CenterStart
        ) { Text("< ${PlanText.BUTTON_BACK}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.tealText) }
        Text(
            "${model.stationName(journey.from)} to ${model.stationName(journey.to)}".uppercase(),
            fontFamily = Anton, fontSize = 30.sp, lineHeight = 32.sp, color = c.head, modifier = Modifier.semantics { heading() }
        )
        Text(PlanText.scheduledTimesSummary(journey), fontSize = 13.sp, color = c.muted)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            journey.legs.forEachIndexed { index, leg ->
                when (leg) {
                    is PlannedLeg.Train -> TrainBlock(model, journey, leg, index, now)
                    is PlannedLeg.Change -> {
                        val label = PlanText.changeRowLabel(leg, model.stationName(leg.from), model.stationName(leg.to))
                        Text(label, fontSize = 13.sp, color = c.muted, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).semantics { contentDescription = label })
                    }
                }
            }
        }
        model.matchMessage?.let { StateCardView(StateCard(StateCard.Tone.WARN, PlanText.COULD_NOT_TRACK_TITLE, it)) }
        if (model.saved.any { it.id == journey.id }) {
            BigButton(PlanText.BUTTON_SAVED, { model.unsave(journey.id) }, style = ButtonStyle.GHOST, description = PlanText.A11Y_SAVED)
        } else {
            BigButton(PlanText.BUTTON_SAVE, { model.save(journey) }, style = ButtonStyle.GHOST, description = PlanText.A11Y_SAVE)
        }
    }
}

@Composable
private fun TrainBlock(model: SessionModel, journey: PlannedJourney, leg: PlannedLeg.Train, index: Int, now: Instant) {
    val c = LocalColors.current
    val scope = rememberCoroutineScope()
    val availability = TrackAvailability.of(leg, now, model.matchBlockedUntil, model.canTrackLeg(now))
    val from = model.stationName(leg.from)
    val to = model.stationName(leg.to)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(14.dp),
        Arrangement.spacedBy(8.dp)
    ) {
        StopRow(PlanText.clock(leg.departure), from)
        StopRow(PlanText.clock(leg.arrival), to)
        Text(PlanText.legOperatorLine(leg.operatorName, leg.headsign), fontSize = 13.sp, color = c.muted)
        BigButton(
            PlanText.BUTTON_TRACK_THIS_TRAIN, { scope.launch { model.trackLeg(journey, index) } },
            enabled = availability.isEnabled, description = PlanText.trackButtonLabel(from, to)
        )
        availability.caption?.let { caption ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (availability == TrackAvailability.Busy) CircularProgressIndicator(Modifier.size(16.dp), color = c.accent, strokeWidth = 2.dp)
                Text(caption, fontSize = 12.sp, color = c.muted)
            }
        }
    }
}

/** Time and station side by side; stacked at large font scales so neither is cut off. */
@Composable
private fun StopRow(time: String, name: String) {
    val c = LocalColors.current
    val stacked = isLargeText()
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        if (stacked) {
            Text(time, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.head)
            Text(name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.head)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                Text(time, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = c.head)
                Text(name, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.head, modifier = Modifier.weight(1f, fill = false))
            }
        }
    }
}
