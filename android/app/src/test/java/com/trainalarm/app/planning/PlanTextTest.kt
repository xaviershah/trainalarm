package com.trainalarm.app.planning

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTextTest {
    private fun at(iso: String) = Instant.parse(iso)

    @Test fun labels() {
        assertEquals(listOf("Direct", "1 change", "2 changes"), listOf(0, 1, 2).map(PlanText::changesLabel))
        assertEquals(listOf("25 min", "1 h", "3 h 51 min", "0 min"), listOf(25, 60, 231, 0).map(PlanText::durationLabel))
        assertEquals("", PlanText.operatorsLabel(emptyList()))
        assertEquals("GWR, Elizabeth line", PlanText.operatorsLabel(listOf("GWR", "Elizabeth line")))
        assertEquals("GWR, LNER", PlanText.operatorsLabel(listOf("GWR", "GWR", "LNER")))
        assertEquals("Track Reading to Paddington", PlanText.trackButtonLabel("Reading", "Paddington"))
    }

    @Test fun changeRows() {
        assertEquals("5 min to change at Paddington", PlanText.changeRowLabel(PlannedLeg.Change("PAD", "PAD", 5, ChangeKind.SAME_STATION), "Paddington", "Paddington"))
        assertEquals("33 min change: Underground to King's Cross", PlanText.changeRowLabel(PlannedLeg.Change("PAD", "KGX", 33, ChangeKind.TUBE), "Paddington", "King's Cross"))
        assertEquals("10 min change: walk to B", PlanText.changeRowLabel(PlannedLeg.Change("A", "B", 10, ChangeKind.WALK), "A", "B"))
    }

    @Test fun whenLabelsAreInLondonTimeWithUsMonthNames() {
        assertEquals("Leave now", PlanText.whenLabel(PlanWhen.Now))
        assertEquals("Leave Wed 1 Jul 08:00", PlanText.whenLabel(PlanWhen.DepartAt(at("2026-07-01T07:00:00Z"))))
        assertEquals("Arrive by Wed 23 Dec 08:00", PlanText.whenLabel(PlanWhen.ArriveBy(at("2026-12-23T08:00:00Z"))))
        assertEquals("Leave Wed 2 Sep 08:00", PlanText.whenLabel(PlanWhen.DepartAt(at("2026-09-02T07:00:00Z"))))
    }

    @Test fun messages() {
        assertEquals("No trains found for this search. Try another time or station.", PlanText.emptyMessage(false))
        assertEquals("Timetables usually reach about five months ahead. Try an earlier date.", PlanText.emptyMessage(true))
        assertEquals("Only trains running today can be tracked.", PlanText.LEG_NOT_TODAY)
        assertEquals("Could not find this train in live data. Try the live departures.", PlanText.LEG_NOT_FOUND)
        assertEquals("Too many requests. Try again in a minute.", PlanText.LEG_RATE_LIMITED)
        assertEquals("Show live departures instead", PlanText.LIVE_INSTEAD)
        val dep = at("2026-12-23T08:34:00Z")
        assertEquals("Next train to Paddington at 08:34, platform 3", PlanText.nextTrain("Paddington", dep, "3"))
        assertEquals("Next train to Paddington at 08:34", PlanText.nextTrain("Paddington", dep, null))
    }

    @Test fun horizonIsDetectedFromTheQueryDate() {
        val now = at("2026-12-21T12:00:00Z")
        assertFalse(PlanText.exceedsHorizon(PlanWhen.DepartAt(now.plusSeconds(139 * 86_400L)), now))
        assertTrue(PlanText.exceedsHorizon(PlanWhen.DepartAt(now.plusSeconds(141 * 86_400L)), now))
        assertFalse(PlanText.exceedsHorizon(PlanWhen.Now, now))
    }

    @Test fun journeySummaryIsSpokenInLondonTime() {
        val dep = at("2026-07-01T07:02:00Z")
        assertEquals("Departs 08:02, arrives 08:27, 25 minutes, direct, GWR", PlanText.journeySummary(PlanFixtures.direct(dep = dep, minutes = 25, id = "x")))
        assertEquals("Departs 08:02, arrives 09:55, 113 minutes, 1 change, GWR, Elizabeth line", PlanText.journeySummary(PlanFixtures.withChange(dep = dep, id = "y")))
    }

    private val leg = PlanFixtures.train("RDG", "PAD", at("2026-12-23T08:00:00Z"), at("2026-12-23T08:25:00Z"), "t", "GWR", "Paddington")

    @Test fun screenWording() {
        val journey = PlanFixtures.journey(leg)
        assertEquals("Scheduled times", PlanText.SCHEDULED_TIMES)
        assertEquals("Scheduled times. Departs 08:00, arrives 08:25, 25 minutes, direct, GWR", PlanText.scheduledTimesSummary(journey))
        assertEquals("Try again in 13 s.", PlanText.retryIn(13))
        assertEquals("Wed 23 Dec. Only trains running today can be tracked.", PlanText.notTodayCaption("Wed 23 Dec"))
        assertEquals("GWR. Towards Paddington", PlanText.legOperatorLine("GWR", "Paddington"))
        assertEquals("GWR", PlanText.legOperatorLine("GWR", ""))
        assertEquals("Finding the train...", PlanText.FINDING_TRAIN)
        assertEquals(
            listOf("Where to?", "Next train", "No journeys", "Could not plan", "Could not track"),
            listOf(PlanText.WHERE_TO, PlanText.NEXT_TRAIN_TITLE, PlanText.NO_JOURNEYS_TITLE, PlanText.COULD_NOT_PLAN_TITLE, PlanText.COULD_NOT_TRACK_TITLE)
        )
        assertEquals("The planner is busy", PlanText.PLANNER_BUSY_TITLE)
        assertEquals("Wait a moment, then try again.", PlanText.PLANNER_BUSY_DETAIL)
        assertEquals("Location is off. Search for your station instead.", PlanText.NEAREST_DENIED)
        assertEquals("Could not find you yet. Search for your station instead.", PlanText.NEAREST_NO_FIX)
        assertEquals("Use my nearest station", PlanText.NEAREST_CHIP)
        assertEquals("Finding your nearest station...", PlanText.NEAREST_FINDING)
        assertEquals(listOf("Plan", "From", "To", "Choose a station", "Where are you now?", "Where are you going?"),
            listOf(PlanText.PLAN_TITLE, PlanText.FROM_TITLE, PlanText.TO_TITLE, PlanText.CHOOSE_STATION, PlanText.FROM_PROMPT, PlanText.TO_PROMPT))
        assertEquals(listOf("Upcoming", "Recent searches", "Past journeys", "Recent"),
            listOf(PlanText.SECTION_UPCOMING, PlanText.SECTION_RECENT, PlanText.SECTION_PAST, PlanText.RECENT_HEADER))
        assertEquals(
            listOf("Search", "Swap", "Earlier", "Later", "Try again", "Live departures", "Track this train", "Track next train", "Dismiss", "Back", "Save for later", "Saved", "Remove", "Again", "Done"),
            listOf(
                PlanText.BUTTON_SEARCH, PlanText.BUTTON_SWAP, PlanText.BUTTON_EARLIER, PlanText.BUTTON_LATER, PlanText.BUTTON_TRY_AGAIN,
                PlanText.BUTTON_LIVE_DEPARTURES, PlanText.BUTTON_TRACK_THIS_TRAIN, PlanText.BUTTON_TRACK_NEXT, PlanText.BUTTON_DISMISS,
                PlanText.BUTTON_BACK, PlanText.BUTTON_SAVE, PlanText.BUTTON_SAVED, PlanText.BUTTON_REMOVE, PlanText.BUTTON_AGAIN, PlanText.BUTTON_DONE
            )
        )
        assertEquals(listOf("When", "Next", "Cancel", "Type a station name", "No station called that"),
            listOf(PlanText.WHEN_DIALOG_TITLE, PlanText.BUTTON_NEXT, PlanText.BUTTON_CANCEL, PlanText.TYPE_STATION_NAME, PlanText.NO_STATION_MATCH))
        assertEquals(listOf("Now", "Leave at", "Arrive by", "Date and time"),
            listOf(PlanText.WHEN_NOW, PlanText.WHEN_LEAVE_AT, PlanText.WHEN_ARRIVE_BY, PlanText.WHEN_DATE_TIME))
    }

    @Test fun rowsAndAccessibilityLabels() {
        val journey = PlanFixtures.journey(leg)
        val sameDay = at("2026-12-23T06:00:00Z")
        val otherDay = at("2026-12-21T06:00:00Z")
        assertEquals("08:00", PlanText.dayAndClock(leg.departure, sameDay))
        assertEquals("Wed 23 Dec 08:00", PlanText.dayAndClock(leg.departure, otherDay))
        assertEquals("Wed 23 Dec 08:00 to 08:25, Direct", PlanText.savedRowDetail(journey, otherDay))
        assertEquals("Reading to Paddington", PlanText.pairTitle("Reading", "Paddington"))
        assertEquals("Today", PlanText.pastDayLabel(leg.departure, sameDay))
        assertEquals("Wed 23 Dec", PlanText.pastDayLabel(leg.departure, otherDay))
        assertEquals("From: not chosen", PlanText.a11yStation("From", null))
        assertEquals("From: Reading", PlanText.a11yStation("From", "Reading"))
        assertEquals("When: Leave now", PlanText.a11yWhen(PlanWhen.Now))
        assertEquals("Track next train to Paddington", PlanText.a11yTrackNext("Paddington"))
        assertEquals("Saved: A to B, departs 08:00", PlanText.a11ySavedRow("A", "B", "08:00"))
        assertEquals("Remove saved journey to B", PlanText.a11yRemoveSaved("B"))
        assertEquals("Search A to B", PlanText.a11ySearchPair("A", "B"))
        assertEquals("Plan A to B again", PlanText.a11yAgain("A", "B"))
        assertEquals(
            listOf("Swap From and To", "Opens the time picker.", "Search journeys", "Show earlier trains", "Show later trains",
                "Shows the trains and changes.", "Show live departures", "Dismiss the next train", "Back to the results",
                "Save this journey for later", "Saved. Double tap to remove from Upcoming."),
            listOf(
                PlanText.A11Y_SWAP, PlanText.A11Y_WHEN_HINT, PlanText.A11Y_SEARCH, PlanText.A11Y_EARLIER, PlanText.A11Y_LATER,
                PlanText.A11Y_OPTION_HINT, PlanText.A11Y_LIVE, PlanText.A11Y_DISMISS_OFFER, PlanText.A11Y_BACK, PlanText.A11Y_SAVE, PlanText.A11Y_SAVED
            )
        )
    }
}
