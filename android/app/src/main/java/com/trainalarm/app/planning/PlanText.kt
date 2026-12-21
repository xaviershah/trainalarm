package com.trainalarm.app.planning

import com.trainalarm.app.TimeText
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every planner string, in one place. iOS: `PlanText.swift`, character for character. */
object PlanText {
    fun changesLabel(n: Int) = if (n == 0) "Direct" else if (n == 1) "1 change" else "$n changes"

    fun durationLabel(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h == 0) "$m min" else if (m == 0) "$h h" else "$h h $m min"
    }

    /** Distinct operators in order of first appearance. */
    fun operatorsLabel(names: List<String>) = names.filter { it.isNotEmpty() }.distinct().joinToString(", ")

    fun changeRowLabel(leg: PlannedLeg.Change, fromName: String, toName: String) = when (leg.kind) {
        ChangeKind.SAME_STATION -> "${leg.minutes} min to change at $fromName"
        ChangeKind.TUBE -> "${leg.minutes} min change: Underground to $toName"
        ChangeKind.WALK -> "${leg.minutes} min change: walk to $toName"
    }

    fun trackButtonLabel(from: String, to: String) = "Track $from to $to"

    fun whenLabel(timing: PlanWhen) = when (timing) {
        PlanWhen.Now -> "Leave now"
        is PlanWhen.DepartAt -> "Leave ${format(timing.at, "EEE d MMM HH:mm")}"
        is PlanWhen.ArriveBy -> "Arrive by ${format(timing.at, "EEE d MMM HH:mm")}"
    }

    /** `HH:mm` in London time. */
    fun clock(at: Instant) = format(at, "HH:mm")

    /** `Locale.US` like `TimeText.dateLabel`, so both platforms print `Jul` and `Sep`. */
    private fun format(at: Instant, pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.US).withZone(LondonTime.zone).format(at)

    fun exceedsHorizon(timing: PlanWhen, now: Instant): Boolean = when (timing) {
        PlanWhen.Now -> false
        is PlanWhen.DepartAt -> timing.at.epochSecond - now.epochSecond > PlanConfig.MAX_DAYS_AHEAD * 86_400L
        is PlanWhen.ArriveBy -> timing.at.epochSecond - now.epochSecond > PlanConfig.MAX_DAYS_AHEAD * 86_400L
    }

    fun emptyMessage(horizonExceeded: Boolean) =
        if (horizonExceeded) "Timetables usually reach about five months ahead. Try an earlier date."
        else "No trains found for this search. Try another time or station."

    fun nextTrain(name: String, departure: Instant, platform: String?) =
        "Next train to $name at ${clock(departure)}" + (platform?.let { ", platform $it" } ?: "")

    fun journeySummary(journey: PlannedJourney): String {
        val minutes = Math.round((journey.arrival.epochSecond - journey.departure.epochSecond) / 60.0).toInt()
        val operators = operatorsLabel(journey.trainLegs.map { it.operatorName })
        return "Departs ${clock(journey.departure)}, arrives ${clock(journey.arrival)}, $minutes minutes, ${changesLabel(journey.changes).lowercase(Locale.ROOT)}" +
            (if (operators.isEmpty()) "" else ", $operators")
    }

    const val LEG_NOT_TODAY = "Only trains running today can be tracked."
    const val LEG_NOT_FOUND = "Could not find this train in live data. Try the live departures."
    const val LEG_RATE_LIMITED = "Too many requests. Try again in a minute."
    const val LIVE_INSTEAD = "Show live departures instead"

    // Screen wording (view strings live here so both platforms share one list)

    const val PLAN_TITLE = "Plan"
    const val WHERE_TO = "Where to?"
    const val SCHEDULED_TIMES = "Scheduled times"
    fun scheduledTimesSummary(journey: PlannedJourney) = "$SCHEDULED_TIMES. ${journeySummary(journey)}"
    const val NEXT_TRAIN_TITLE = "Next train"
    const val NO_JOURNEYS_TITLE = "No journeys"
    const val COULD_NOT_PLAN_TITLE = "Could not plan"
    const val PLANNER_BUSY_TITLE = "The planner is busy"
    const val PLANNER_BUSY_DETAIL = "Wait a moment, then try again."
    const val COULD_NOT_TRACK_TITLE = "Could not track"
    fun legOperatorLine(operatorName: String, headsign: String) =
        listOf(operatorName, if (headsign.isEmpty()) "" else "Towards $headsign").filter { it.isNotEmpty() }.joinToString(". ")
    const val FINDING_TRAIN = "Finding the train..."
    fun retryIn(seconds: Int) = "Try again in $seconds s."
    fun notTodayCaption(day: String) = "$day. $LEG_NOT_TODAY"

    const val NEAREST_CHIP = "Use my nearest station"
    const val NEAREST_FINDING = "Finding your nearest station..."
    const val NEAREST_DENIED = "Location is off. Search for your station instead."
    const val NEAREST_NO_FIX = "Could not find you yet. Search for your station instead."

    const val FROM_TITLE = "From"
    const val TO_TITLE = "To"
    const val CHOOSE_STATION = "Choose a station"
    const val FROM_PROMPT = "Where are you now?"
    const val TO_PROMPT = "Where are you going?"

    const val SECTION_UPCOMING = "Upcoming"
    const val SECTION_RECENT = "Recent searches"
    const val SECTION_PAST = "Past journeys"
    const val RECENT_HEADER = "Recent"

    const val BUTTON_SEARCH = "Search"
    const val BUTTON_SWAP = "Swap"
    const val BUTTON_EARLIER = "Earlier"
    const val BUTTON_LATER = "Later"
    const val BUTTON_TRY_AGAIN = "Try again"
    const val BUTTON_LIVE_DEPARTURES = "Live departures"
    const val BUTTON_TRACK_THIS_TRAIN = "Track this train"
    const val BUTTON_TRACK_NEXT = "Track next train"
    const val BUTTON_DISMISS = "Dismiss"
    const val BUTTON_BACK = "Back"
    const val BUTTON_SAVE = "Save for later"
    const val BUTTON_SAVED = "Saved"
    const val BUTTON_REMOVE = "Remove"
    const val BUTTON_AGAIN = "Again"
    const val BUTTON_DONE = "Done"

    // Android only (iOS uses system controls for these)
    const val WHEN_DIALOG_TITLE = "When"
    const val BUTTON_NEXT = "Next"
    const val BUTTON_CANCEL = "Cancel"
    const val TYPE_STATION_NAME = "Type a station name"
    const val NO_STATION_MATCH = "No station called that"

    const val WHEN_NOW = "Now"
    const val WHEN_LEAVE_AT = "Leave at"
    const val WHEN_ARRIVE_BY = "Arrive by"
    const val WHEN_DATE_TIME = "Date and time"

    /** "Tue 22 Dec 15:10" or just "15:10" on the same London day as [now]. */
    fun dayAndClock(date: Instant, now: Instant) = (TimeText.dateLabel(date, now)?.let { "$it " } ?: "") + clock(date)
    fun pairTitle(from: String, to: String) = "$from to $to"
    fun savedRowDetail(journey: PlannedJourney, now: Instant) =
        "${dayAndClock(journey.departure, now)} to ${clock(journey.arrival)}, ${changesLabel(journey.changes)}"
    fun pastDayLabel(date: Instant, now: Instant) = TimeText.dateLabel(date, now) ?: "Today"

    // Accessibility labels of the new controls
    fun a11yStation(title: String, name: String?) = "$title: ${name ?: "not chosen"}"
    const val A11Y_SWAP = "Swap From and To"
    fun a11yWhen(timing: PlanWhen) = "When: ${whenLabel(timing)}"
    const val A11Y_WHEN_HINT = "Opens the time picker."
    const val A11Y_SEARCH = "Search journeys"
    const val A11Y_EARLIER = "Show earlier trains"
    const val A11Y_LATER = "Show later trains"
    const val A11Y_OPTION_HINT = "Shows the trains and changes."
    const val A11Y_LIVE = "Show live departures"
    fun a11yTrackNext(name: String) = "Track next train to $name"
    const val A11Y_DISMISS_OFFER = "Dismiss the next train"
    const val A11Y_BACK = "Back to the results"
    const val A11Y_SAVE = "Save this journey for later"
    const val A11Y_SAVED = "Saved. Double tap to remove from Upcoming."
    fun a11ySavedRow(from: String, to: String, departs: String) = "Saved: $from to $to, departs $departs"
    fun a11yRemoveSaved(name: String) = "Remove saved journey to $name"
    fun a11ySearchPair(from: String, to: String) = "Search $from to $to"
    fun a11yAgain(from: String, to: String) = "Plan $from to $to again"
}
