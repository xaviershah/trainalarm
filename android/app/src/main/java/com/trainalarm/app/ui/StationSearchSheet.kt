package com.trainalarm.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.SessionModel
import com.trainalarm.app.model.Station
import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.theme.LocalColors

/**
 * Picks a station. [onPick] decides what the choice means (the live pair on Home, the plan pair on Plan), so
 * this sheet never touches the model's selection itself. A blank query lists the recent stations.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StationSearchSheet(model: SessionModel, title: String, prompt: String, onPick: (Station) -> Unit, onDismiss: () -> Unit) {
    val c = LocalColors.current
    var query by remember { mutableStateOf("") }
    val results = model.search(query)
    val recent = model.recentStations
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.bg, contentColor = c.text) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$title. $prompt" },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.head, unfocusedTextColor = c.head, cursorColor = c.head,
                    focusedLabelColor = c.text, unfocusedLabelColor = c.muted,
                    focusedBorderColor = c.text, unfocusedBorderColor = c.muted
                ),
                label = { Text(prompt) }
            )
            when {
                query.isBlank() && recent.isEmpty() -> Text(PlanText.TYPE_STATION_NAME, color = c.muted, modifier = Modifier.padding(vertical = 16.dp))
                query.isBlank() -> {
                    Text(PlanText.RECENT_HEADER, fontSize = 13.sp, color = c.muted, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp).semantics { heading() })
                    StationList(recent, onPick, onDismiss)
                }
                results.isEmpty() -> Text(PlanText.NO_STATION_MATCH, color = c.muted, modifier = Modifier.padding(vertical = 16.dp))
                else -> StationList(results, onPick, onDismiss)
            }
        }
    }
}

@Composable
private fun StationList(stations: List<Station>, onPick: (Station) -> Unit, onDismiss: () -> Unit) {
    val c = LocalColors.current
    LazyColumn {
        items(stations, key = { it.id }) { station ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { onPick(station); onDismiss() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(station.name, color = c.head, modifier = Modifier.weight(1f))
                Text(station.id, fontSize = 12.sp, color = c.muted)
            }
        }
    }
}
