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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.theme.Anton
import com.trainalarm.app.theme.LocalColors
import java.time.Instant

/** Upcoming (saved), Recent searches and Past journeys. Each section is hidden when empty, so a first run shows none. */
@Composable
fun PlanListsScreen(model: SessionModel) {
    val c = LocalColors.current
    val now = Instant.now()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (model.saved.isNotEmpty()) Section(PlanText.SECTION_UPCOMING) {
            model.saved.forEach { journey ->
                val from = model.stationName(journey.from)
                val to = model.stationName(journey.to)
                RowCard {
                    Column(
                        Modifier.weight(1f).tapTarget().clickable(role = Role.Button) { model.selectJourney(journey) }
                            .semantics { contentDescription = PlanText.a11ySavedRow(from, to, PlanText.dayAndClock(journey.departure, now)) },
                        Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
                    ) {
                        Text(PlanText.pairTitle(from, to), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.head)
                        Text(PlanText.savedRowDetail(journey, now), fontSize = 13.sp, color = c.muted)
                    }
                    RowAction(PlanText.BUTTON_REMOVE, PlanText.a11yRemoveSaved(to), bold = false) { model.unsave(journey.id) }
                }
            }
        }
        if (model.recents.isNotEmpty()) Section(PlanText.SECTION_RECENT) {
            model.recents.forEach { pair ->
                val from = model.stationName(pair.from)
                val to = model.stationName(pair.to)
                RowCard {
                    Box(
                        Modifier.weight(1f).tapTarget().clickable(role = Role.Button) { model.usePair(pair) }
                            .semantics { contentDescription = PlanText.a11ySearchPair(from, to) },
                        contentAlignment = Alignment.CenterStart
                    ) { Text(PlanText.pairTitle(from, to), fontSize = 14.sp, color = c.head) }
                }
            }
        }
        if (model.history.isNotEmpty()) Section(PlanText.SECTION_PAST) {
            model.history.forEach { entry ->
                val from = model.stationName(entry.from)
                val to = model.stationName(entry.to)
                RowCard {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) {
                        Text(PlanText.pairTitle(from, to), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = c.head)
                        Text(PlanText.pastDayLabel(entry.departure, now), fontSize = 13.sp, color = c.muted)
                    }
                    RowAction(PlanText.BUTTON_AGAIN, PlanText.a11yAgain(from, to), bold = true) { model.again(entry) }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    val c = LocalColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), fontFamily = Anton, fontSize = 20.sp, color = c.head, modifier = Modifier.semantics { heading() })
        content()
    }
}

@Composable
private fun RowCard(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val c = LocalColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), content = content
    )
}

@Composable
private fun RowAction(text: String, description: String, bold: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    Box(
        Modifier.tapTarget().clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) { Text(text, fontSize = 13.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = c.tealText) }
}
