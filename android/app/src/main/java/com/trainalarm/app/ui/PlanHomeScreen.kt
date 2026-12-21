package com.trainalarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.BoardState
import com.trainalarm.app.NearestFailure
import com.trainalarm.app.PlanState
import com.trainalarm.app.SessionModel
import com.trainalarm.app.SessionPhase
import com.trainalarm.app.model.Station
import com.trainalarm.app.planning.LondonTime
import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.planning.PlanWhen
import com.trainalarm.app.theme.Anton
import com.trainalarm.app.theme.LocalColors
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.launch

/**
 * The Plan tab when a planner exists. It only ever uses `setPlanFrom`/`setPlanTo`, never `selectFrom`/`selectTo`,
 * so planning does not trigger the live-board load; the board appears only after "Live departures".
 */
@Composable
fun PlanHomeScreen(model: SessionModel, isDemo: Boolean) {
    val c = LocalColors.current
    val scope = rememberCoroutineScope()
    var picking by rememberSaveable { mutableStateOf<Boolean?>(null) }   // true = From, false = To
    var showWhen by rememberSaveable { mutableStateOf(false) }
    val large = isLargeText()
    DisposableEffect(Unit) {
        model.reloadPlanStores()
        onDispose { model.leavePlanScreen() }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(PlanText.PLAN_TITLE.uppercase(), fontFamily = Anton, fontSize = 20.sp, color = c.head, modifier = Modifier.semantics { heading() })
            if (isDemo) Pill("Demo data")
        }
        model.nextOffer?.let { NextTrainCard(model, it) }
        val journey = model.selectedJourney
        if (journey != null) {
            JourneyDetailScreen(model, journey)
        } else {
            if (model.planState == PlanState.Idle) {
                Text(
                    PlanText.WHERE_TO.uppercase(), fontFamily = Anton, fontSize = if (large) 34.sp else 58.sp,
                    lineHeight = if (large) 36.sp else 58.sp, color = c.head, modifier = Modifier.semantics { heading() }
                )
            }
            SearchCard(model, large, { picking = it }, { showWhen = true })
            if (model.planFrom == null) NearestChip(model) { scope.launch { model.useNearestStationForPlan() } }
            if (model.planState != PlanState.Idle) PlanResultsScreen(model) else PlanListsScreen(model)
            if (model.planFrom != null && model.planTo != null && model.planState == PlanState.Idle) {
                BigButton(PlanText.BUTTON_LIVE_DEPARTURES, { scope.launch { model.showLiveDepartures() } }, style = ButtonStyle.GHOST, description = PlanText.A11Y_LIVE)
            }
            if (model.board !is BoardState.Idle) BoardSection(model)
        }
    }
    picking?.let { isFrom ->
        StationSearchSheet(
            model, if (isFrom) PlanText.FROM_TITLE else PlanText.TO_TITLE, if (isFrom) PlanText.FROM_PROMPT else PlanText.TO_PROMPT,
            onPick = { station: Station -> if (isFrom) model.setPlanFrom(station) else model.setPlanTo(station) },
            onDismiss = { picking = null }
        )
    }
    if (showWhen) WhenDialogs(model) { showWhen = false }
    if (model.phase == SessionPhase.Confirming) ConfirmSheet(model)
}

@Composable
private fun SearchCard(model: SessionModel, large: Boolean, pick: (Boolean) -> Unit, openWhen: () -> Unit) {
    val c = LocalColors.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surface).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        StationRow(PlanText.FROM_TITLE, model.planFrom) { pick(true) }
        StationRow(PlanText.TO_TITLE, model.planTo) { pick(false) }
        val swap: @Composable () -> Unit = {
            Box(
                Modifier.tapTarget().clickable(role = Role.Button) { model.swapPlanStations() }.semantics { contentDescription = PlanText.A11Y_SWAP },
                contentAlignment = Alignment.CenterStart
            ) { Text(PlanText.BUTTON_SWAP, fontSize = 13.sp, color = c.text) }
        }
        val whenButton: @Composable () -> Unit = {
            Box(
                Modifier.tapTarget().clickable(role = Role.Button, onClickLabel = PlanText.A11Y_WHEN_HINT, onClick = openWhen)
                    .semantics { contentDescription = PlanText.a11yWhen(model.planWhen) },
                contentAlignment = if (large) Alignment.CenterStart else Alignment.CenterEnd
            ) { Text(PlanText.whenLabel(model.planWhen), fontSize = 13.sp, color = c.text) }
        }
        if (large) Column { swap(); whenButton() }
        else Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { swap(); whenButton() }
        BigButton(PlanText.BUTTON_SEARCH, { scope.launch { model.searchPlans() } }, enabled = model.canSearchPlans, description = PlanText.A11Y_SEARCH)
    }
}

@Composable
private fun StationRow(title: String, station: Station?, onClick: () -> Unit) {
    val c = LocalColors.current
    Column(
        Modifier.fillMaxWidth().tapTarget().clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = PlanText.a11yStation(title, station?.name) }
    ) {
        Text(title, fontSize = 12.sp, color = c.muted)
        Text(station?.name ?: PlanText.CHOOSE_STATION, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (station == null) c.muted else c.head)
    }
}

/** Fills the plan's From only; the live-board pair is not touched. */
@Composable
private fun NearestChip(model: SessionModel, onClick: () -> Unit) {
    val c = LocalColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.tapTarget().clip(CircleShape).border(1.5.dp, c.muted.copy(alpha = 0.6f), CircleShape)
                .clickable(enabled = !model.isFindingNearest, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) { Text(if (model.isFindingNearest) PlanText.NEAREST_FINDING else PlanText.NEAREST_CHIP, fontSize = 13.sp, color = c.text) }
        model.nearestFailure?.let {
            Text(if (it == NearestFailure.PERMISSION_DENIED) PlanText.NEAREST_DENIED else PlanText.NEAREST_NO_FIX, fontSize = 13.sp, color = c.muted)
        }
    }
}

/** The pure part of the When flow: what the pickers' choices mean as a [PlanWhen], to the minute. */
internal fun chosenWhen(mode: Int, dateMillisUtc: Long?, hour: Int, minute: Int, now: Instant): PlanWhen? {
    if (mode == 0) return PlanWhen.Now
    val millis = dateMillisUtc ?: return null
    val floor = now.truncatedTo(ChronoUnit.MINUTES)   // a time earlier today is not offered: it becomes "this minute"
    val at = maxOf(LondonTime.pickerInstant(millis, hour, minute).truncatedTo(ChronoUnit.MINUTES), floor)
    return if (mode == 1) PlanWhen.DepartAt(at) else PlanWhen.ArriveBy(at)
}

/**
 * Now, Leave at, Arrive by. "Leave at" and "Arrive by" go on to a date picker (bounded by `PlanConfig.MAX_DAYS_AHEAD`)
 * and then a time picker; the pair is read as London time. Only a changed value reaches the model.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhenDialogs(model: SessionModel, onClose: () -> Unit) {
    val c = LocalColors.current
    val today = LondonTime.dayOf(Instant.now())
    val existing = when (val w = model.planWhen) { PlanWhen.Now -> null; is PlanWhen.DepartAt -> w.at; is PlanWhen.ArriveBy -> w.at }
    var mode by rememberSaveable { mutableIntStateOf(when (model.planWhen) { PlanWhen.Now -> 0; is PlanWhen.DepartAt -> 1; is PlanWhen.ArriveBy -> 2 }) }
    var step by rememberSaveable { mutableIntStateOf(0) }   // 0 = mode, 1 = date, 2 = time
    val initial = (existing ?: Instant.now()).atZone(LondonTime.zone)
    val startDay = if (existing != null && !initial.toLocalDate().isBefore(today)) initial.toLocalDate() else today
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = startDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = LondonTime.isSelectablePickerDay(utcTimeMillis, today)
        }
    )
    val timeState = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    fun apply() {
        val chosen = chosenWhen(mode, dateState.selectedDateMillis, timeState.hour, timeState.minute, Instant.now()) ?: return
        if (chosen != model.planWhen) model.setPlanWhen(chosen)
        onClose()
    }
    when (step) {
        0 -> AlertDialog(
            onDismissRequest = onClose,
            title = { Text(PlanText.WHEN_DIALOG_TITLE) },
            text = {
                Column {
                    listOf(PlanText.WHEN_NOW, PlanText.WHEN_LEAVE_AT, PlanText.WHEN_ARRIVE_BY).forEachIndexed { index, label ->
                        Row(
                            Modifier.fillMaxWidth().tapTarget().selectable(selected = mode == index, role = Role.RadioButton) { mode = index },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            androidx.compose.material3.RadioButton(selected = mode == index, onClick = null)
                            Text(label, color = c.head)
                        }
                    }
                }
            },
            confirmButton = { TextButton({ if (mode == 0) apply() else step = 1 }) { Text(if (mode == 0) PlanText.BUTTON_DONE else PlanText.BUTTON_NEXT) } },
            dismissButton = { TextButton(onClose) { Text(PlanText.BUTTON_CANCEL) } }
        )
        1 -> DatePickerDialog(
            onDismissRequest = onClose,
            confirmButton = { TextButton({ step = 2 }, enabled = dateState.selectedDateMillis != null) { Text(PlanText.BUTTON_NEXT) } },
            dismissButton = { TextButton({ step = 0 }) { Text(PlanText.BUTTON_BACK) } }
        ) { DatePicker(dateState, title = { Text(PlanText.WHEN_DATE_TIME, Modifier.padding(start = 24.dp, top = 16.dp)) }) }
        else -> AlertDialog(
            onDismissRequest = onClose,
            text = { TimePicker(timeState) },
            confirmButton = { TextButton({ apply() }) { Text(PlanText.BUTTON_DONE) } },
            dismissButton = { TextButton({ step = 1 }) { Text(PlanText.BUTTON_BACK) } }
        )
    }
}
