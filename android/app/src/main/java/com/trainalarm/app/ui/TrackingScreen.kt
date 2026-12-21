package com.trainalarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.res.Configuration
import com.trainalarm.app.EndReason
import com.trainalarm.app.MapGrace
import com.trainalarm.app.RouteMap
import com.trainalarm.app.RouteMapModel
import com.trainalarm.app.RouteTimeline
import com.trainalarm.app.SessionModel
import com.trainalarm.app.StateCard
import com.trainalarm.app.TimeText
import com.trainalarm.app.TrackingCards
import com.trainalarm.app.TrackingDisplay
import com.trainalarm.app.theme.Anton
import com.trainalarm.app.theme.LocalColors
import com.trainalarm.app.theme.Palette
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TrackingScreen(model: SessionModel) {
    val c = LocalColors.current
    val scope = rememberCoroutineScope()
    val now by produceState(Instant.now()) { while (true) { value = Instant.now(); delay(1000) } }
    val d = model.display
    val from = model.from
    val to = model.to
    val timeline = if (from != null && to != null) RouteTimeline.make(model.liveStops, from.id, to.id, now) else null
    // The last route that could be drawn, kept (not observed) so a one-tick gap does not rebuild the map view.
    val memory = remember { MapMemory() }
    // Set when the map's style never loaded; the map area then stays hidden and this is today's screen.
    var mapFailed by remember { mutableStateOf(false) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val current = if (from != null && to != null) RouteMapModel.make(model.liveStops, from.id, to.id, now, d) else null
    val shownMap = MapGrace.shown(current, memory.route, memory.at, now)
    if (current != null && current.bounds != null) { memory.route = current; memory.at = now }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val mapHeight = (maxHeight * 0.28f).coerceIn(170.dp, 260.dp)
        Column(Modifier.fillMaxSize()) {
            // The map is fixed at the top; the content below scrolls. Hidden in landscape, after a failure, or with no route.
            if (shownMap != null && !mapFailed && !landscape) {
                RouteMapView(shownMap, now, LocalColors.current.tokens == Palette.dark, { mapFailed = true }, Modifier.fillMaxWidth().height(mapHeight))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp), Arrangement.spacedBy(14.dp)) {
                Hero(model, d, now)
                AlarmCard(model, d)
                TrackingCards.make(d, model.to?.name ?: "Your stop").forEach { StateCardView(it) }
                if (timeline != null) RouteTimelineView(timeline, d, model.routeChanged)
                Text(TrackingCards.footer(d.locationOff), fontSize = 13.sp, color = c.muted)
            }
            BigButton("I'm off", { scope.launch { model.imOff() } }, Modifier.padding(18.dp))
        }
    }
}

private class MapMemory { var route: RouteMap? = null; var at: Instant? = null }

@Composable
private fun Hero(model: SessionModel, d: TrackingDisplay, now: Instant) {
    val c = LocalColors.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.teal).padding(18.dp), Arrangement.spacedBy(6.dp)) {
        Text((model.to?.name ?: "").uppercase(), fontFamily = Anton, fontSize = 26.sp, color = c.onTeal)
        val eta = d.eta
        if (eta != null) {
            DotTime(TimeText.countdown(Duration.between(now, eta).seconds), 84.dp, c.onTeal)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("to go. Arrives", fontSize = 13.sp, color = c.onTeal)
                DotTime(TimeText.clock(eta), 22.dp, c.onTeal)
                val delay = d.delayMinutes
                // The ON_TEAL pill would vanish on the teal card, so "early" uses the plain (surface) pill.
                if (delay != null && delay > 0) Pill("$delay min late", PillStyle.LATE)
                else if (delay != null && delay < 0) Pill("${-delay} min early", PillStyle.PLAIN)
            }
        }
    }
}

@Composable
private fun AlarmCard(model: SessionModel, d: TrackingDisplay) {
    val c = LocalColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text("Alarm", fontSize = 12.sp, color = c.muted)
            d.alarmAt?.let { DotTime(TimeText.clock(it), 34.dp, c.head) }
            model.confirm?.leadMinutes?.let { Text(leadValueLine(it), fontSize = 13.sp, color = c.muted) }
        }
        if (d.alarmNotSet) Pill("NOT SET", PillStyle.BAD) else Text("Set", fontWeight = FontWeight.Bold, color = c.tealText)
    }
}

@Composable
fun StateCardView(card: StateCard) {
    val c = LocalColors.current
    val prominent = card.tone == StateCard.Tone.WARN || card.tone == StateCard.Tone.INFO
    val background = when (card.tone) {
        StateCard.Tone.WARN -> c.accent
        StateCard.Tone.INFO -> c.teal
        else -> c.surface
    }
    val titleColor = when (card.tone) {
        StateCard.Tone.WARN -> c.onAccent
        StateCard.Tone.INFO -> c.onTeal
        else -> c.head
    }
    val detailColor = when (card.tone) {
        StateCard.Tone.WARN -> c.onAccent
        StateCard.Tone.INFO -> c.onTeal
        else -> c.text
    }
    val outline = if (card.tone == StateCard.Tone.ERROR) Modifier.border(1.5.dp, c.bad, RoundedCornerShape(18.dp)) else Modifier
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(background).then(outline).padding(horizontal = 16.dp, vertical = 14.dp),
        Arrangement.spacedBy(3.dp)
    ) {
        if (prominent) Text(card.title.uppercase(), fontFamily = Anton, fontSize = 24.sp, lineHeight = 24.sp, color = titleColor)
        else Text(card.title, fontWeight = FontWeight.Bold, color = titleColor)
        Text(card.detail, fontSize = 13.sp, color = detailColor)
    }
}

@Composable
fun EndedScreen(model: SessionModel, reason: EndReason) {
    val card = when (reason) {
        EndReason.ARRIVED -> StateCard(StateCard.Tone.INFO, "Arrived", "${model.to?.name ?: "Your stop"}. Tracking has stopped and the alarm is cleared.")
        EndReason.IM_OFF -> StateCard(StateCard.Tone.PLAIN, "Tracking stopped", "Your alarm is cleared. Safe travels.")
    }
    Column(Modifier.fillMaxSize().padding(18.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
        StateCardView(card)
        val offer = model.nextOffer
        if (reason == EndReason.ARRIVED && offer != null) NextTrainCard(model, offer)
        BigButton("Back to start", { model.returnHome() }, style = ButtonStyle.GHOST)
    }
}
