package com.trainalarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.RouteTimeline
import com.trainalarm.app.RouteTimeline.RowState
import com.trainalarm.app.RouteTimelineText
import com.trainalarm.app.TimeText
import com.trainalarm.app.TrackingDisplay
import com.trainalarm.app.theme.AppColors
import com.trainalarm.app.theme.LocalColors

private val LineWidth = 2.dp
private val Gutter = 22.dp

private sealed interface Entry {
    data class Item(val item: RouteTimeline.Item) : Entry
    data class Marker(val text: String) : Entry
}

/** The items with the position marker slotted in: before the row the train is heading to, after the row it is at. */
private fun entries(timeline: RouteTimeline, marker: String?): List<Entry> {
    val items = timeline.items()
    if (marker == null) return items.map { Entry.Item(it) }
    val out = mutableListOf<Entry>()
    var placed = false
    fun place() { if (!placed) { out.add(Entry.Marker(marker)); placed = true } }
    val position = timeline.position
    if (position is RouteTimeline.Position.BeforeBoarding) place()
    for (item in items) {
        if (item is RouteTimeline.Item.Row && position is RouteTimeline.Position.Between && item.row.index >= position.to.index) place()
        out.add(Entry.Item(item))
        if (item is RouteTimeline.Item.Row && position is RouteTimeline.Position.AtStop && item.row.index == position.row.index) place()
    }
    place()
    return out
}

/**
 * The tracking screen's route: a header line and a vertical timeline with an estimated position marker.
 * Words come from [RouteTimelineText]; this only lays them out. No map, no GPS.
 */
@Composable
fun RouteTimelineView(timeline: RouteTimeline, display: TrackingDisplay, routeChanged: Boolean) {
    val c = LocalColors.current
    val notice = RouteTimelineText.notice(display)
    val marker = if (notice == null) RouteTimelineText.positionLabel(timeline) else null
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        Text(RouteTimelineText.header(timeline), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = c.head,
            modifier = Modifier.semantics { heading() })
        if (routeChanged) Pill(RouteTimelineText.ROUTE_CHANGED, PillStyle.LATE)
        if (notice != null) Pill(notice, if (display.cancelled) PillStyle.BAD else PillStyle.PLAIN)
        Column(Modifier.fillMaxWidth()) {
            for (entry in entries(timeline, marker)) {
                when (entry) {
                    is Entry.Item -> when (val item = entry.item) {
                        is RouteTimeline.Item.Row -> TimelineRow(item.row, display.eta, c)
                        else -> CollapseLine(RouteTimelineText.collapseLabel(item), c)
                    }
                    is Entry.Marker -> MarkerLine(entry.text, c)
                }
            }
        }
    }
}

/** The vertical line through the gutter, drawn behind a row. */
private fun Modifier.timelineLine(c: AppColors): Modifier = drawBehind {
    val w = LineWidth.toPx()
    drawRect(c.muted.copy(alpha = 0.6f), Offset(Gutter.toPx() / 2 - w / 2, 0f), Size(w, size.height))
}

@Composable
private fun TimelineRow(row: RouteTimeline.Row, eta: java.time.Instant?, c: AppColors) {
    val shown = RouteTimelineText.display(row, eta)
    val highlighted = row.state == RowState.NEXT || row.state == RowState.AT_STOP
    val onTeal = row.isDestination
    val text = if (onTeal) c.onTeal else if (highlighted) c.head else c.text
    val label = RouteTimelineText.rowLabel(row, eta)
    Row(
        Modifier.fillMaxWidth()
            .timelineLine(c)
            .alpha(if (row.state == RowState.PASSED) 0.5f else 1f)
            .clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(Modifier.width(Gutter), contentAlignment = Alignment.Center) { Dot(row, c) }
        Row(
            Modifier.weight(1f)
                .then(if (onTeal) Modifier.clip(RoundedCornerShape(14.dp)).background(c.teal) else Modifier)
                .padding(vertical = 9.dp)
                .padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                row.stop.station.name,
                fontSize = if (highlighted || onTeal) 17.sp else 15.sp,
                fontWeight = if (highlighted || onTeal) FontWeight.Bold else FontWeight.Normal,
                textDecoration = if (row.isCancelled) TextDecoration.LineThrough else null,
                color = text,
                modifier = Modifier.weight(1f)
            )
            val delay = shown.delayMinutes
            if (delay != null && delay != 0 && row.state != RowState.PASSED && !row.isCancelled) {
                // "Early" uses the plain pill (the ON_TEAL pill would vanish), like the hero.
                Pill(if (delay > 0) "$delay min late" else "${-delay} min early", if (delay > 0) PillStyle.LATE else PillStyle.PLAIN)
            }
            shown.time?.let { DotTime(TimeText.clock(it), 20.dp, text, Modifier.alpha(if (row.isCancelled) 0.6f else 1f)) }
        }
    }
}

@Composable
private fun Dot(row: RouteTimeline.Row, c: AppColors) {
    val highlighted = row.state == RowState.NEXT || row.state == RowState.AT_STOP
    val size: Dp = if (highlighted) 16.dp else 10.dp
    val fill = when {
        highlighted -> c.accent
        row.isDestination -> c.teal
        row.state == RowState.PASSED -> c.muted
        else -> c.surface
    }
    val ring = if (row.state == RowState.PASSED) c.muted else c.teal
    Box(
        Modifier.size(size).clip(CircleShape).background(fill)
            .then(if (highlighted) Modifier else Modifier.border(2.dp, ring, CircleShape))
    )
}

@Composable
private fun CollapseLine(label: String, c: AppColors) {
    Row(
        Modifier.fillMaxWidth().timelineLine(c).padding(vertical = 6.dp).clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Spacer(Modifier.width(Gutter))
        Text(label, fontSize = 13.sp, color = c.muted)
    }
}

@Composable
private fun MarkerLine(label: String, c: AppColors) {
    Row(
        Modifier.fillMaxWidth().timelineLine(c).padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(Gutter).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(c.onAccent))
        }
        Text(label, fontSize = 13.sp, fontStyle = FontStyle.Italic, color = c.tealText)
    }
}
