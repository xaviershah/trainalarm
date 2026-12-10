package com.trainalarm.app

import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.ActiveJourneyRecord
import com.trainalarm.app.tracking.EtaSource
import com.trainalarm.app.tracking.InMemoryActiveJourneyStore
import com.trainalarm.app.tracking.FailureKind
import com.trainalarm.app.tracking.TrackerEvent
import com.trainalarm.app.tracking.FakeAlarmScheduler
import com.trainalarm.app.tracking.FakeClock
import com.trainalarm.app.tracking.FakeLocationSource
import com.trainalarm.app.tracking.ServiceBuilder
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionModelTest {
    private class ScriptedProvider : TrainDataProvider {
        var board: () -> List<Service> = { listOf(ServiceBuilder.happyPath()) }
        var details: () -> Service = { ServiceBuilder.happyPath() }
        var boardCalls = 0
        var detailCalls = 0
        var lastCallingAt: Station? = null
        override suspend fun searchStations(query: String): List<Station> = emptyList()
        override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
            boardCalls += 1
            lastCallingAt = callingAt
            return board()
        }
        override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service {
            detailCalls += 1
            return details()
        }
    }

    private class FakePermissions : PermissionsGateway {
        override var requiredKinds = listOf(PermissionKind.ALARM)
        override var optionalKinds = listOf(PermissionKind.LOCATION)
        override val settingsOnlyKinds = listOf(PermissionKind.BACKGROUND_LOCATION)
        val statuses = mutableMapOf(PermissionKind.ALARM to PermissionStatus.GRANTED, PermissionKind.LOCATION to PermissionStatus.GRANTED)
        val answers = mutableMapOf<PermissionKind, PermissionStatus>()
        val requested = mutableListOf<PermissionKind>()
        override fun status(kind: PermissionKind) = statuses[kind] ?: PermissionStatus.GRANTED
        override suspend fun request(kind: PermissionKind): PermissionStatus {
            kotlinx.coroutines.yield()   // a real prompt suspends; let a second caller run meanwhile
            requested += kind
            return answers[kind] ?: status(kind)
        }
    }

    private class MemoryKeyValues : KeyValues {
        val map = mutableMapOf<String, Any>()
        override fun getString(key: String) = map[key] as? String
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String) = map[key] as? Int
        override fun putInt(key: String, value: Int) { map[key] = value }
    }

    private class Harness(scope: CoroutineScope, now: String, onTrackerEvent: ((TrackerEvent) -> Unit)? = null) {
        val directory = StationDirectory.parse(
            """[{"crs":"WAT","name":"London Waterloo","lat":51.5031,"lon":-0.1132},{"crs":"WOK","name":"Woking","lat":51.3189,"lon":-0.5569},{"crs":"BSK","name":"Basingstoke","lat":51.2686,"lon":-1.0872}]"""
        )
        val provider = ScriptedProvider()
        val scheduler = FakeAlarmScheduler()
        val clock = FakeClock(ServiceBuilder.time(now))
        val permissions = FakePermissions()
        val settings = SettingsStore(MemoryKeyValues())
        val journeys = InMemoryActiveJourneyStore()
        val model = SessionModel(provider, scheduler, directory, FakeLocationSource(), clock, permissions, settings, scope,
            onTrackerEvent = onTrackerEvent, activeJourneys = journeys)
        val wat = directory.station("WAT")!!
        val bsk = directory.station("BSK")!!
    }

    private fun run(now: String = "07:00:00", onTrackerEvent: ((TrackerEvent) -> Unit)? = null, block: suspend Harness.() -> Unit) =
        runBlocking<Unit> { Harness(this, now, onTrackerEvent).block() }

    @Test
    fun everyTrackerEvent_isReportedToTheHookEvenWhenTheModelIgnoresIt() {
        val seen = mutableListOf<TrackerEvent>()
        val event = TrackerEvent.DestinationLost(ServiceBuilder.time("07:10:00"))
        run(onTrackerEvent = { seen.add(it) }) { model.handle(event) }   // phase is Selecting: ignored by the model
        assertEquals(listOf<TrackerEvent>(event), seen)
    }

    /** Picks WAT to BSK, loads the board, and chooses the first train. */
    private suspend fun Harness.confirmed(lead: Int? = 15) {
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        val loaded = model.board as BoardState.Loaded
        model.choose(loaded.services[0])
        if (lead != null) model.setLead(lead)
    }

    @Test fun search_usesTheDirectory() = run { assertEquals(listOf("WOK"), model.search("woki").map { it.id }) }

    @Test fun theBoardNeedsTwoDifferentStations() = run {
        model.selectFrom(wat)
        assertFalse(model.canLoadBoard)
        model.selectTo(wat)
        assertFalse(model.canLoadBoard)
        model.loadBoard()
        assertEquals(BoardState.Idle, model.board)
        assertEquals(0, provider.boardCalls)
    }

    @Test fun theBoardIsFilteredToTrainsCallingAtTheDestination() = run {
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        assertEquals("BSK", provider.lastCallingAt?.id)
        assertEquals(1, (model.board as BoardState.Loaded).services.size)
    }

    @Test fun anEmptyBoardIsEmptyNotAnError() = run {
        provider.board = { emptyList() }
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        assertEquals(BoardState.Empty, model.board)
    }

    @Test fun rateLimitedShowsTheRateLimitedState() = run {
        provider.board = { throw ProviderError.RateLimited(30) }
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        assertEquals(BoardState.RateLimited, model.board)
    }

    @Test fun http429ShowsTheRateLimitedState() = run {
        provider.board = { throw ProviderError.Http(429) }
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        assertEquals(BoardState.RateLimited, model.board)
    }

    @Test fun anotherErrorShowsAMessage() = run {
        provider.board = { throw ProviderError.Network("offline") }
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        assertEquals(BoardState.Failed("Can't reach the train data. Check your connection and try again."), model.board)
    }

    @Test fun refreshingTheBoardTooSoonIsIgnoredUnlessForced() = run {
        model.selectFrom(wat)
        model.selectTo(bsk)
        model.loadBoard()
        model.loadBoard()
        assertEquals(1, provider.boardCalls)
        clock.tick(21.0)
        model.loadBoard()
        assertEquals(2, provider.boardCalls)
        model.loadBoard(force = true)
        assertEquals(3, provider.boardCalls)
    }

    @Test fun choosingATrainFindsTheArrivalAtTheDestination() = run {
        confirmed(lead = null)
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals(ServiceBuilder.time("08:52:00"), model.confirm?.arrival)
    }

    @Test fun aTrainThatDoesNotCallAtTheDestinationCannotStart() = run {
        provider.details = { ServiceBuilder.service(listOf(ServiceBuilder.stop("WAT"), ServiceBuilder.stop("WOK", scheduledArrival = "08:23:00"))) }
        confirmed()
        assertNull(model.confirm?.arrival)
        assertFalse(model.canStart)
    }

    @Test fun firstRunHasNoLeadTimeAndCannotStartUntilOneIsChosen() = run {
        confirmed(lead = null)
        assertNull(model.confirm?.leadMinutes)
        assertFalse(model.canStart)
        model.setLead(15)
        assertTrue(model.canStart)
        assertEquals(ServiceBuilder.time("08:37:00"), model.alarmAt)
    }

    @Test fun everyMinuteFromOneToThirtyIsAcceptedAndMovesTheAlarmTime() = run {
        confirmed(lead = null)
        model.setLead(1)
        assertEquals(ServiceBuilder.time("08:51:00"), model.alarmAt)
        model.setLead(7)
        assertEquals(ServiceBuilder.time("08:45:00"), model.alarmAt)
        model.setLead(30)
        assertEquals(ServiceBuilder.time("08:22:00"), model.alarmAt)
    }

    @Test fun aLeadTimeOutsideOneToThirtyIsIgnored() = run {
        confirmed(lead = 10)
        model.setLead(0)
        assertEquals(10, model.confirm?.leadMinutes)
        model.setLead(31)
        assertEquals(10, model.confirm?.leadMinutes)
    }

    @Test fun aSavedDefaultLeadTimePrefillsTheChoice() = run {
        settings.setDefaultLeadMinutes(10)
        confirmed(lead = null)
        assertEquals(10, model.confirm?.leadMinutes)
    }

    @Test fun anArrivalSoonerThanTheLeadTimeRingsStraightAway() = run(now = "08:50:00") {
        confirmed(lead = 10)
        assertTrue(model.ringsStraightAway)
    }

    @Test fun aRefusedAlarmPermissionBlocksStart() = run {
        permissions.statuses[PermissionKind.ALARM] = PermissionStatus.DENIED
        confirmed()
        model.start()
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals(PermissionKind.ALARM, model.blockedPermission)
        assertEquals(emptyList<Instant>(), scheduler.attempts)
        assertEquals(emptyList<PermissionKind>(), permissions.requested)
    }

    @Test fun aRefusedLocationPermissionIsAWarningNotABlock() = run {
        permissions.statuses[PermissionKind.LOCATION] = PermissionStatus.NOT_DETERMINED
        permissions.answers[PermissionKind.LOCATION] = PermissionStatus.DENIED
        confirmed()
        model.start()
        assertEquals(SessionPhase.Tracking, model.phase)
        assertEquals(listOf(PermissionKind.LOCATION), model.permissionWarnings)
        assertTrue(model.display.locationOff)
        model.imOff()
    }

    @Test fun startNeverRequestsTheSettingsOnlyBackgroundLocationPermission() = run {
        permissions.statuses[PermissionKind.BACKGROUND_LOCATION] = PermissionStatus.NOT_DETERMINED
        confirmed()
        model.start()
        assertFalse(PermissionKind.BACKGROUND_LOCATION in permissions.requested)
        assertFalse(PermissionKind.BACKGROUND_LOCATION in model.permissionWarnings)
        model.imOff()
    }

    @Test fun aGrantedLocationPermission_leavesTheNoticeOff() = run {
        confirmed()
        model.start()
        assertFalse(model.display.locationOff)
        model.imOff()
    }

    @Test fun theLocationNotice_survivesTrackerEvents() = run {
        permissions.statuses[PermissionKind.LOCATION] = PermissionStatus.DENIED
        confirmed()
        model.start()
        model.handle(TrackerEvent.FeedLost(null, FailureKind.Network))
        assertTrue(model.display.locationOff)
        assertTrue(model.display.feedLost)
        model.imOff()
    }

    @Test fun startSchedulesTheTimetableAlarmAndSavesTheLeadTime() = run {
        confirmed(lead = 15)
        model.start()
        clock.awaitSleepCount(1)
        assertEquals(SessionPhase.Tracking, model.phase)
        assertEquals(ServiceBuilder.time("08:37:00"), scheduler.scheduled.first())
        assertEquals(15, settings.defaultLeadMinutes.value)
        assertEquals(60.0, model.trackerConfig?.pollInterval)
        assertEquals(900.0, model.trackerConfig?.leadTime)
        model.imOff()
    }

    @Test fun aSecondStartWhileAPermissionPromptIsOpenDoesNothing() = run {
        permissions.statuses[PermissionKind.ALARM] = PermissionStatus.NOT_DETERMINED
        permissions.answers[PermissionKind.ALARM] = PermissionStatus.GRANTED
        confirmed(lead = 15)
        coroutineScope {
            launch { model.start() }
            launch { model.start() }
        }
        clock.awaitSleepCount(1)
        assertEquals(1, scheduler.attempts.size)
        model.imOff()
    }

    @Test fun imOffStopsTheTrackerCancelsTheAlarmAndEnds() = run {
        confirmed()
        model.start()
        clock.awaitSleepCount(1)
        model.imOff()
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
        assertEquals(1, scheduler.cancelCount)
        model.returnHome()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(BoardState.Idle, model.board)
    }

    // Active journey record

    private fun oldRecord() = ActiveJourneyRecord("OLD", "WAT", "WOK", 5, t("06:00:00"), t("06:10:00"))

    @Test fun theRecordIsSavedOnceTheSchedulerAcceptsTheFirstAlarm() = run {
        journeys.save(oldRecord())
        tracking()
        assertEquals(
            ActiveJourneyRecord(ServiceBuilder.HAPPY_PATH_ID, "WAT", "BSK", 15, t("08:37:00"), t("08:52:00")),
            journeys.load()
        )
        model.imOff()
    }

    @Test fun aRefusedScheduleKeepsTheOldRecord() = run {
        journeys.save(oldRecord())
        scheduler.failuresRemaining = 1
        tracking()
        waitUntil { model.display.alarmNotSet }
        assertEquals(oldRecord(), journeys.load())
        clock.tick(60.0)   // the retry is accepted
        waitUntil { journeys.load() != oldRecord() }
        assertEquals(t("08:37:00"), journeys.load()?.alarmAt)
        model.imOff()
    }

    @Test fun imOffClearsTheRecord() = run {
        tracking()
        assertTrue(journeys.load() != null)
        model.imOff()
        assertNull(journeys.load())
    }

    @Test fun imOffClearsTheRecordEvenWhenStoppingTheTrackerThrows() = run {
        tracking()
        scheduler.cancelFailure = IllegalStateException("cancel failed")
        try { model.imOff() } catch (e: IllegalStateException) { /* the clear must not depend on stop succeeding */ }
        assertNull(journeys.load())
    }

    @Test fun arrivalClearsTheRecord() = run {
        tracking()
        assertTrue(journeys.load() != null)
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        assertNull(journeys.load())
    }

    @Test fun anAcceptedScheduleAfterTheSessionEndedDoesNotLeaveARecord() = run {
        tracking()
        model.imOff()
        clock.tick(60.0)
        yield()
        assertNull(journeys.load())
    }

    // Stale results (generation guards)

    private class GatedProvider : TrainDataProvider {
        val boardWaiters = mutableListOf<CompletableDeferred<List<Service>>>()
        val detailWaiters = mutableListOf<CompletableDeferred<Service>>()
        override suspend fun searchStations(query: String): List<Station> = emptyList()
        override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> {
            val d = CompletableDeferred<List<Service>>()
            boardWaiters += d
            return d.await()
        }
        override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service {
            val d = CompletableDeferred<Service>()
            detailWaiters += d
            return d.await()
        }
        suspend fun waitForBoardCalls(n: Int) { while (boardWaiters.size < n) yield() }
        suspend fun waitForDetailCalls(n: Int) { while (detailWaiters.size < n) yield() }
    }

    private class GatedHarness(scope: CoroutineScope) {
        val directory = StationDirectory.parse(
            """[{"crs":"WAT","name":"London Waterloo","lat":51.5031,"lon":-0.1132},{"crs":"WOK","name":"Woking","lat":51.3189,"lon":-0.5569},{"crs":"BSK","name":"Basingstoke","lat":51.2686,"lon":-1.0872}]"""
        )
        val provider = GatedProvider()
        val model = SessionModel(provider, FakeAlarmScheduler(), directory, FakeLocationSource(), FakeClock(ServiceBuilder.time("07:00:00")),
            FakePermissions(), SettingsStore(MemoryKeyValues()), scope)
        val wat = directory.station("WAT")!!
        val bsk = directory.station("BSK")!!
        val wok = directory.station("WOK")!!
    }

    private fun gated(block: suspend CoroutineScope.(GatedHarness) -> Unit) = runBlocking<Unit> { block(GatedHarness(this)) }

    @Test fun aBoardResponseAfterTheStationChangedIsDiscarded() = gated { h ->
        h.model.selectFrom(h.wat)
        h.model.selectTo(h.bsk)
        val load = launch { h.model.loadBoard() }
        h.provider.waitForBoardCalls(1)
        h.model.selectTo(h.wok)
        h.provider.boardWaiters[0].complete(listOf(ServiceBuilder.happyPath()))
        load.join()
        assertEquals(BoardState.Idle, h.model.board)
    }

    @Test fun theNewerOfTwoOutOfOrderBoardResponsesWins() = gated { h ->
        h.model.selectFrom(h.wat)
        h.model.selectTo(h.bsk)
        val first = launch { h.model.loadBoard() }
        h.provider.waitForBoardCalls(1)
        val second = launch { h.model.loadBoard(force = true) }
        h.provider.waitForBoardCalls(2)
        h.provider.boardWaiters[1].complete(emptyList())
        second.join()
        h.provider.boardWaiters[0].complete(listOf(ServiceBuilder.happyPath()))
        first.join()
        assertEquals(BoardState.Empty, h.model.board)
    }

    private fun gatedChoose(change: (SessionModel, GatedHarness) -> Unit) = gated { h ->
        h.model.selectFrom(h.wat)
        h.model.selectTo(h.bsk)
        val load = launch { h.model.loadBoard() }
        h.provider.waitForBoardCalls(1)
        h.provider.boardWaiters[0].complete(listOf(ServiceBuilder.happyPath()))
        load.join()
        val services = (h.model.board as BoardState.Loaded).services
        val choose = launch { h.model.choose(services[0]) }
        h.provider.waitForDetailCalls(1)
        change(h.model, h)
        h.provider.detailWaiters[0].complete(ServiceBuilder.happyPath())
        choose.join()
        assertEquals(SessionPhase.Selecting, h.model.phase)
        assertNull(h.model.confirm)
    }

    @Test fun aChooseResultAfterGoingBackIsDiscarded() = gatedChoose { m, _ -> m.backToSelecting() }

    @Test fun aChooseResultAfterTheStationChangedIsDiscarded() = gatedChoose { m, h -> m.selectTo(h.wok) }

    // Tracker events

    private fun t(hhmmss: String) = ServiceBuilder.time(hhmmss)

    private suspend fun Harness.tracking() {
        confirmed(lead = 15)
        model.start()
        clock.awaitSleepCount(1)
    }

    private suspend fun waitUntil(condition: () -> Boolean) = withTimeout(2_000) { while (!condition()) yield() }

    @Test fun startShowsTheInitialDisplay() = run {
        tracking()
        assertEquals(t("08:52:00"), model.display.eta)
        assertEquals(t("08:47:00"), model.display.scheduledArrival)
        assertEquals(5, model.display.delayMinutes)
        assertEquals(t("08:37:00"), model.display.alarmAt)
        model.imOff()
    }

    @Test fun etaChangedUpdatesArrivalDelayAndAlarm() = run {
        tracking()
        model.handle(TrackerEvent.EtaChanged(t("08:52:00"), t("08:57:00"), t("08:42:00")))
        assertEquals(t("08:57:00"), model.display.eta)
        assertEquals(10, model.display.delayMinutes)
        assertEquals(t("08:42:00"), model.display.alarmAt)
        assertFalse(model.display.isEstimated)
        model.imOff()
    }

    @Test fun etaEstimatedIsLabelledAsAnEstimate() = run {
        tracking()
        model.handle(TrackerEvent.EtaEstimated(t("08:55:00"), EtaSource.GPS_PACE, 120.0, true))
        assertEquals(t("08:55:00"), model.display.eta)
        assertTrue(model.display.isEstimated)
        assertEquals(EtaSource.GPS_PACE, model.display.estimateSource)
        model.imOff()
    }

    @Test fun cancelledAndDroppedShowCardsAndKeepTrackingAndTheAlarm() = run {
        tracking()
        model.handle(TrackerEvent.ServiceCancelled(t("08:10:00")))
        model.handle(TrackerEvent.DestinationLost(t("08:11:00")))
        assertTrue(model.display.cancelled)
        assertTrue(model.display.destinationDropped)
        assertEquals(SessionPhase.Tracking, model.phase)
        assertEquals(0, scheduler.cancelCount)
        model.imOff()
    }

    @Test fun destinationRestoredClearsTheCards() = run {
        tracking()
        model.handle(TrackerEvent.DestinationLost(t("08:11:00")))
        model.handle(TrackerEvent.ServiceCancelled(t("08:12:00")))
        model.handle(TrackerEvent.DestinationRestored(t("08:53:00")))
        assertFalse(model.display.cancelled)
        assertFalse(model.display.destinationDropped)
        assertEquals(t("08:53:00"), model.display.eta)
        model.imOff()
    }

    @Test fun feedLostShowsHealthAndRecoveredClearsIt() = run {
        tracking()
        model.handle(TrackerEvent.FeedLost(t("08:00:00"), FailureKind.Network))
        assertTrue(model.display.feedLost)
        assertEquals(t("08:00:00"), model.display.lastGoodAt)
        assertFalse(model.display.rateLimited)
        model.handle(TrackerEvent.FeedRecovered(300.0, t("08:56:00"), null))
        assertFalse(model.display.feedLost)
        assertEquals(t("08:56:00"), model.display.eta)
        model.imOff()
    }

    @Test fun aFeedLossFromHttp429ShowsRateLimited() = run {
        tracking()
        model.handle(TrackerEvent.FeedLost(null, FailureKind.Http(429)))
        assertTrue(model.display.rateLimited)
        model.handle(TrackerEvent.FeedRecovered(60.0, null, null))
        assertFalse(model.display.rateLimited)
        model.imOff()
    }

    @Test fun alarmSchedulingFailedShowsAlarmNotSetUntilAnEtaChangeSucceeds() = run {
        tracking()
        model.handle(TrackerEvent.AlarmSchedulingFailed(t("08:37:00"), "refused"))
        assertTrue(model.display.alarmNotSet)
        model.handle(TrackerEvent.EtaChanged(t("08:52:00"), t("08:53:00"), t("08:38:00")))
        assertFalse(model.display.alarmNotSet)
        model.imOff()
    }

    @Test fun aRetryThatSucceedsClearsAlarmNotSetWithoutAnEtaChange() = run {
        scheduler.failuresRemaining = 1
        tracking()
        waitUntil { model.display.alarmNotSet }
        clock.tick(60.0)
        waitUntil { !model.display.alarmNotSet }
        assertEquals(1, scheduler.scheduled.size)
        model.imOff()
    }

    @Test fun repeatedEventsDoNotToggleState() = run {
        tracking()
        model.handle(TrackerEvent.FeedLost(t("08:00:00"), FailureKind.Network))
        val once = model.display
        model.handle(TrackerEvent.FeedLost(t("08:00:00"), FailureKind.Network))
        assertEquals(once, model.display)
        model.handle(TrackerEvent.DestinationLost(t("08:11:00")))
        model.handle(TrackerEvent.DestinationRestored(null))
        model.handle(TrackerEvent.DestinationLost(t("08:20:00")))
        assertTrue(model.display.destinationDropped)
        model.imOff()
    }

    @Test fun arrivedStopsTheTrackerAndEndsTheSession() = run {
        tracking()
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        assertEquals(1, scheduler.cancelCount)
    }

    @Test fun eventsAfterTheSessionEndedAreIgnored() = run {
        tracking()
        model.imOff()
        val before = model.display
        model.handle(TrackerEvent.FeedLost(null, FailureKind.Network))
        assertEquals(before, model.display)
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
    }

    @Test fun theAlarmRingingMovesToRingingAndImOffStillEndsTheSession() = run {
        model.alarmRang()
        assertEquals(SessionPhase.Selecting, model.phase)
        tracking()
        model.alarmRang()
        assertEquals(SessionPhase.Ringing, model.phase)
        model.imOff()
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
    }

    @Test fun trackerDelaysFlowThroughToTheDisplay() = run {
        tracking()
        provider.details = { ServiceBuilder.happyPath(destinationEstimate = "08:57:00") }
        clock.tick(60.0)
        waitUntil { model.display.eta == t("08:57:00") }
        assertEquals(10, model.display.delayMinutes)
        model.imOff()
    }

    // Event collector lifetime

    @Test fun aLateTrackerEventAfterImOffDoesNotChangeTheDisplay() = run {
        tracking()
        model.imOff()
        val before = model.display
        provider.details = { ServiceBuilder.happyPath(destinationEstimate = "08:57:00") }
        clock.tick(60.0)
        repeat(50) { yield() }
        assertEquals(before, model.display)
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
    }

    @Test fun aSecondSessionIsNotAffectedByEventsBufferedFromTheFirst() = run {
        tracking()
        provider.details = { ServiceBuilder.happyPath(destinationEstimate = "08:57:00") }
        clock.tick(60.0)   // the first tracker's delay event is now queued for the collector, which has not run yet
        model.imOff()
        model.returnHome()
        provider.details = { ServiceBuilder.happyPath() }
        confirmed(lead = 15)
        model.start()
        repeat(50) { yield() }
        assertEquals(t("08:52:00"), model.display.eta)
        assertEquals(SessionPhase.Tracking, model.phase)
        model.imOff()
    }

    @Test fun arrivalFromTheEventStreamStillFinishesTheEndOfSessionWork() = runBlocking<Unit> {
        val h = Harness(this, "07:00:00")
        var stopped = 0
        val control = object : LocationControl {
            override fun start(): Boolean = true
            override fun stop() { stopped += 1 }
        }
        val model = SessionModel(h.provider, h.scheduler, h.directory, FakeLocationSource(), h.clock, h.permissions, h.settings, this, locationControl = control)
        model.selectFrom(h.wat)
        model.selectTo(h.bsk)
        model.loadBoard()
        model.choose((model.board as BoardState.Loaded).services[0])
        model.setLead(15)
        model.start()
        h.clock.awaitSleepCount(1)
        h.clock.tick(3 * 3600.0)   // 10:00, past the 08:52 arrival plus the grace period
        waitUntil { model.phase == SessionPhase.Ended(EndReason.ARRIVED) }
        assertEquals(1, stopped)
        assertTrue(h.scheduler.cancelCount >= 1)   // the tracker cancels on arrival, and the model stops it too
    }

    // Double events

    @Test fun feedRecoveredWithNoPriorLossChangesNothing() = run {
        tracking()
        val before = model.display
        model.handle(TrackerEvent.FeedRecovered(0.0, null, null))
        assertEquals(before, model.display)
        assertFalse(model.display.feedLost)
        assertFalse(model.display.rateLimited)
        assertEquals(SessionPhase.Tracking, model.phase)
        model.imOff()
    }

    @Test fun ringingDeliveredTwiceStaysRinging() = run {
        tracking()
        val before = model.display
        model.alarmRang()
        model.alarmRang()
        assertEquals(SessionPhase.Ringing, model.phase)
        assertEquals(before, model.display)
        model.imOff()
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
    }

    @Test fun arrivedTwiceEndsOnceAndCancelsTheAlarmOnce() = run {
        tracking()
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        assertEquals(1, scheduler.cancelCount)
    }

    @Test fun anyEventAfterArrivedIsIgnored() = run {
        tracking()
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        val before = model.display
        model.handle(TrackerEvent.FeedLost(null, FailureKind.Http(429)))
        model.handle(TrackerEvent.EtaChanged(t("08:52:00"), t("09:10:00"), t("08:55:00")))
        model.handle(TrackerEvent.ServiceCancelled(t("08:53:00")))
        model.alarmRang()
        assertEquals(before, model.display)
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
    }

    @Test fun aNon429FeedLossAfterA429ClearsRateLimitedAndKeepsFeedLost() = run {
        tracking()
        model.handle(TrackerEvent.FeedLost(t("08:00:00"), FailureKind.Http(429)))
        assertTrue(model.display.rateLimited)
        model.handle(TrackerEvent.FeedLost(t("08:01:00"), FailureKind.Network))
        assertFalse(model.display.rateLimited)
        assertTrue(model.display.feedLost)
        assertEquals(t("08:01:00"), model.display.lastGoodAt)
        model.imOff()
    }

    // Live stops (the wrapper runs under runBlocking here: Main.immediate is not unit-testable without kotlinx-coroutines-test)

    private fun stopsOf(service: Service) = service.journey.stops

    private suspend fun Harness.waitForPolls(baseline: Int, n: Int = 1) {
        waitUntil { provider.detailCalls >= baseline + n }
        repeat(50) { yield() }
    }

    @Test fun liveStops_startAsTheConfirmSnapshotsStops() = run {
        assertEquals(emptyList<Stop>(), model.liveStops)
        tracking()
        assertEquals(stopsOf(ServiceBuilder.happyPath()), model.liveStops)
        assertFalse(model.routeChanged)
        model.imOff()
    }

    @Test fun liveStops_updateAfterASuccessfulPollWithNoExtraProviderCalls() = run {
        tracking()
        val baseline = provider.detailCalls
        val refreshed = ServiceBuilder.happyPath(destinationEstimate = "08:57:00")
        provider.details = { refreshed }
        clock.tick(60.0)
        waitUntil { model.liveStops == stopsOf(refreshed) }
        waitForPolls(baseline)
        assertEquals("one tracker poll, one provider call: the wrapper adds none", 1, provider.detailCalls - baseline)
        assertEquals(1, provider.boardCalls)
        assertEquals(t("08:57:00"), model.display.eta)
        model.imOff()
    }

    @Test fun aFailedPoll_leavesLiveStopsAlone() = run {
        tracking()
        val before = model.liveStops
        val baseline = provider.detailCalls
        provider.details = { throw ProviderError.Network("offline") }
        clock.tick(60.0)
        waitForPolls(baseline)
        assertEquals(1, provider.detailCalls - baseline)
        assertEquals(before, model.liveStops)
        assertFalse(model.routeChanged)
        model.imOff()
    }

    @Test fun aRefreshOfAnotherServiceId_isIgnored() = run {
        tracking()
        val before = model.liveStops
        model.serviceRefreshed(ServiceBuilder.happyPath(destinationEstimate = "09:10:00", id = "gb-nr:OTHER:2026-09-13"), model.trackerGeneration)
        assertEquals(before, model.liveStops)
        model.imOff()
    }

    @Test fun aRefreshWithTheCurrentToken_isApplied() = run {
        tracking()
        val refreshed = ServiceBuilder.happyPath(destinationEstimate = "09:10:00")
        model.serviceRefreshed(refreshed, model.trackerGeneration)
        assertEquals(stopsOf(refreshed), model.liveStops)
        model.imOff()
    }

    @Test fun aStaleToken_isIgnoredAfterImOffAndANewStartOfTheSameTrain() = run {
        tracking()
        val oldToken = model.trackerGeneration
        model.imOff()
        model.returnHome()
        tracking()
        assertTrue(model.trackerGeneration != oldToken)
        val before = model.liveStops
        model.serviceRefreshed(ServiceBuilder.happyPath(destinationEstimate = "09:10:00"), oldToken)
        assertEquals(before, model.liveStops)
        model.imOff()
    }

    @Test fun aRefresh_isIgnoredAfterImOff() = run {
        tracking()
        val token = model.trackerGeneration
        model.imOff()
        val before = model.liveStops
        model.serviceRefreshed(ServiceBuilder.happyPath(destinationEstimate = "09:10:00"), token)
        assertEquals(before, model.liveStops)
        assertTrue("imOff bumps the token", model.trackerGeneration != token)
    }

    @Test fun aRefresh_isIgnoredAfterArrival() = run {
        tracking()
        val token = model.trackerGeneration
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        assertTrue("arrival bumps the token", model.trackerGeneration != token)
        val before = model.liveStops
        model.serviceRefreshed(ServiceBuilder.happyPath(destinationEstimate = "09:10:00"), token)
        model.serviceRefreshed(ServiceBuilder.happyPath(destinationEstimate = "09:10:00"), model.trackerGeneration)
        assertEquals(before, model.liveStops)
    }

    @Test fun returnHome_clearsLiveStopsAndRouteChangedAndBumpsTheToken() = run {
        tracking()
        val token = model.trackerGeneration
        model.serviceRefreshed(ServiceBuilder.service(listOf(ServiceBuilder.stop("WAT"))), token)
        assertTrue(model.routeChanged)
        model.imOff()
        model.returnHome()
        assertEquals(emptyList<Stop>(), model.liveStops)
        assertFalse(model.routeChanged)
        assertTrue(model.trackerGeneration > token)
    }

    @Test fun anUnchangedRefresh_doesNotRepublish() = run {
        tracking()
        val before = model.liveStops
        model.serviceRefreshed(ServiceBuilder.happyPath(), model.trackerGeneration)
        assertSame("an equal list must not be assigned", before, model.liveStops)
        model.serviceRefreshed(ServiceBuilder.happyPath(destinationEstimate = "08:58:00"), model.trackerGeneration)
        assertNotSame("a changed list is assigned", before, model.liveStops)
        model.imOff()
    }

    @Test fun aRefreshedListWithoutTheDestination_keepsTheLastTimelineAndFlagsTheRoute() = run {
        tracking()
        val kept = model.liveStops
        val noBsk = ServiceBuilder.service(listOf(
            ServiceBuilder.stop("WAT"),
            ServiceBuilder.stop("WOK", scheduledArrival = "08:23:00", estimatedArrival = "08:27:00")))
        model.serviceRefreshed(noBsk, model.trackerGeneration)
        assertSame(kept, model.liveStops)
        assertTrue(model.routeChanged)
        val back = ServiceBuilder.happyPath(destinationEstimate = "08:55:00")
        model.serviceRefreshed(back, model.trackerGeneration)
        assertFalse(model.routeChanged)
        assertEquals(stopsOf(back), model.liveStops)
        model.imOff()
    }

    @Test fun routeChanged_isClearedWhenANewJourneyBegins() = run {
        tracking()
        model.serviceRefreshed(ServiceBuilder.service(listOf(ServiceBuilder.stop("WAT"))), model.trackerGeneration)
        assertTrue(model.routeChanged)
        model.imOff()
        model.returnHome()
        tracking()
        assertFalse(model.routeChanged)
        model.imOff()
    }

    @Test fun resume_wiresLiveStopsFromTheFreshSnapshotAndKeepsThemLive() = resumeRun {
        model.resumeIfNeeded()
        assertEquals(ServiceBuilder.happyPath().journey.stops, model.liveStops)
        clock.awaitSleepCount(1)
        val refreshed = ServiceBuilder.happyPath(destinationEstimate = "08:57:00")
        scripted.details = { refreshed }
        clock.tick(60.0)
        waitUntil { model.liveStops == refreshed.journey.stops }
        model.imOff()
    }

    // Resume (spec "Resume")

    private class ResumeControl : LocationControl {
        var started = 0
        var stopped = 0
        override fun start(): Boolean { started += 1; return true }
        override fun stop() { stopped += 1 }
    }

    private class ResumeRig(scope: CoroutineScope, now: String = "08:00:00", saved: ActiveJourneyRecord? = null, provider: TrainDataProvider? = null) {
        val directory = StationDirectory.parse(
            """[{"crs":"WAT","name":"London Waterloo","lat":51.5031,"lon":-0.1132},{"crs":"WOK","name":"Woking","lat":51.3189,"lon":-0.5569},{"crs":"BSK","name":"Basingstoke","lat":51.2686,"lon":-1.0872}]"""
        )
        val scripted = ScriptedProvider()
        val scheduler = FakeAlarmScheduler()
        val clock = FakeClock(ServiceBuilder.time(now))
        val permissions = FakePermissions()
        val journeys = InMemoryActiveJourneyStore().also { if (saved != null) it.save(saved) }
        val control = ResumeControl()
        val model = SessionModel(provider ?: scripted, scheduler, directory, FakeLocationSource(), clock, permissions,
            SettingsStore(MemoryKeyValues()), scope, locationControl = control, activeJourneys = journeys)
    }

    private fun resumeRun(now: String = "08:00:00", saved: ActiveJourneyRecord? = record(), block: suspend ResumeRig.() -> Unit) =
        runBlocking<Unit> { ResumeRig(this, now, saved).block() }

    private fun record(alarmAt: String = "08:37:00", eta: String? = "08:52:00", destination: String = "BSK") =
        ActiveJourneyRecord(ServiceBuilder.HAPPY_PATH_ID, "WAT", destination, 15, t(alarmAt), eta?.let { t(it) })

    @Test fun resume_restoresTheTrackingSession() = resumeRun {
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Tracking, model.phase)
        assertEquals("WAT", model.from?.id)
        assertEquals("BSK", model.to?.id)
        assertEquals(15, model.confirm?.leadMinutes)
        assertEquals(t("08:52:00"), model.display.eta)
        assertEquals(t("08:47:00"), model.display.scheduledArrival)
        assertEquals(t("08:37:00"), model.display.alarmAt)
        assertFalse(model.display.locationOff)
        assertEquals(1, control.started)
        assertTrue("resume never prompts", permissions.requested.isEmpty())
        assertEquals(record(), journeys.load())
        clock.awaitSleepCount(1)
        model.imOff()
    }

    @Test fun resume_withLocationNotGrantedStartsNoLocationAndWarns() = resumeRun {
        permissions.statuses[PermissionKind.LOCATION] = PermissionStatus.NOT_DETERMINED
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Tracking, model.phase)
        assertEquals(0, control.started)
        assertTrue(model.display.locationOff)
        assertTrue(permissions.requested.isEmpty())
        clock.awaitSleepCount(1)
        model.imOff()
    }

    @Test fun resume_recordOlderThanTheEtaPlusAnHourIsClearedAndIgnored() = resumeRun(now = "09:53:00") {
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertNull(journeys.load())
        assertEquals(1, control.stopped)
        assertTrue(scheduler.attempts.isEmpty())
    }

    @Test fun resume_recordWithNoEtaExpiresAnHourAfterTheAlarmTime() = resumeRun(now = "09:38:00", saved = record(eta = null)) {
        model.resumeIfNeeded()
        assertNull(journeys.load())
        assertEquals(SessionPhase.Selecting, model.phase)
    }

    @Test fun resume_aPassedAlarmWithinTheExpiryWindowIsClearedByRuleTwo() = resumeRun(now = "09:00:00") {
        model.resumeIfNeeded()
        assertNull(journeys.load())
        assertEquals(SessionPhase.Selecting, model.phase)
    }

    @Test fun resume_anAlarmTimeThatHasPassedIsClearedWithoutRingingAgain() = resumeRun(now = "08:37:00") {
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertNull(journeys.load())
        assertTrue(scheduler.attempts.isEmpty())
        assertEquals(1, control.stopped)
    }

    @Test fun resume_noRecordStopsLocationAndStaysHome() = resumeRun(saved = null) {
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(1, control.stopped)
        assertEquals(0, control.started)
    }

    @Test fun resume_aFailedFetchKeepsTheRecordAndStaysHome() = resumeRun {
        scripted.details = { throw ProviderError.Network("offline") }
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(record(), journeys.load())
        assertEquals(0, control.started)
        assertFalse(model.isResuming)
    }

    @Test fun resume_aRateLimitedFetchKeepsTheRecordAndStaysHome() = resumeRun {
        scripted.details = { throw ProviderError.RateLimited(30) }
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(record(), journeys.load())
    }

    @Test fun resume_anHttp429FetchKeepsTheRecordAndStaysHome() = resumeRun {
        scripted.details = { throw ProviderError.Http(429) }
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(record(), journeys.load())
    }

    @Test fun resume_anUnexpectedExceptionKeepsTheRecordAndStaysHome() = resumeRun {
        scripted.details = { throw IllegalStateException("mapper blew up") }
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(record(), journeys.load())
        assertFalse(model.isResuming)
        assertEquals(0, control.started)
        assertEquals(0, clock.sleepCount)
    }

    @Test fun resume_aStationMissingFromTheDirectoryKeepsTheRecordAndStaysHome() = resumeRun(saved = record(destination = "XXX")) {
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(record(destination = "XXX"), journeys.load())
        assertEquals(0, control.started)
    }

    @Test fun resume_anUnchangedEtaMakesNoSchedulerCall() = resumeRun {
        model.resumeIfNeeded()
        clock.awaitSleepCount(1)
        assertTrue(scheduler.attempts.isEmpty())
        model.imOff()
    }

    @Test fun resume_aShiftedEtaSchedulesOnceAndUpdatesTheRecord() = resumeRun {
        scripted.details = { ServiceBuilder.happyPath(destinationEstimate = "09:07:00") }
        model.resumeIfNeeded()
        clock.awaitSleepCount(1)
        assertEquals(listOf(t("08:52:00")), scheduler.attempts)
        waitUntil { journeys.load()?.alarmAt == t("08:52:00") }
        model.imOff()
    }

    private class GatedResumeRig(scope: CoroutineScope, saved: ActiveJourneyRecord?) {
        val provider = GatedProvider()
        val rig = ResumeRig(scope, saved = saved, provider = provider)
        val model get() = rig.model
    }

    private fun gatedResume(block: suspend CoroutineScope.(GatedResumeRig) -> Unit) =
        runBlocking<Unit> { block(GatedResumeRig(this, record())) }

    @Test fun resume_aSecondCallWhileOneIsInFlightDoesNothing() = gatedResume { g ->
        val first = launch { g.model.resumeIfNeeded() }
        g.provider.waitForDetailCalls(1)
        assertTrue(g.model.isResuming)
        g.model.resumeIfNeeded()          // returns at once
        assertEquals(1, g.provider.detailWaiters.size)
        g.provider.detailWaiters[0].complete(ServiceBuilder.happyPath())
        first.join()
        assertEquals(SessionPhase.Tracking, g.model.phase)
        assertFalse(g.model.isResuming)
        g.model.resumeIfNeeded()          // not selecting any more: still one tracker
        assertEquals(1, g.provider.detailWaiters.size)
        g.rig.clock.awaitSleepCount(1)
        g.model.imOff()
    }

    @Test fun resume_returnHomeDuringAResumeDropsTheResult() = gatedResume { g ->
        val resume = launch { g.model.resumeIfNeeded() }
        g.provider.waitForDetailCalls(1)
        g.model.returnHome()
        g.provider.detailWaiters[0].complete(ServiceBuilder.happyPath())
        resume.join()
        assertEquals(SessionPhase.Selecting, g.model.phase)
        assertNull(g.model.from)
        assertEquals(record(), g.rig.journeys.load())
        assertFalse(g.model.isResuming)
    }

    @Test fun imOff_withNoTrackerStillCancelsTheAlarmOnceAndClearsTheRecord() = resumeRun {
        model.imOff()
        assertEquals(1, scheduler.cancelCount)
        assertNull(journeys.load())
        assertEquals(1, control.stopped)
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
    }

    @Test fun imOff_withNoTrackerSurvivesAThrowingCancel() = resumeRun {
        scheduler.cancelFailure = IllegalStateException("boom")
        model.imOff()
        assertNull(journeys.load())
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
    }

    @Test fun imOff_duringAnInFlightResumeLeavesNoTracker() = gatedResume { g ->
        val resume = launch { g.model.resumeIfNeeded() }
        g.provider.waitForDetailCalls(1)
        g.model.imOff()
        g.provider.detailWaiters[0].complete(ServiceBuilder.happyPath())
        resume.join()
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), g.model.phase)
        assertNull(g.model.from)
        assertNull(g.rig.journeys.load())
        assertEquals(1, g.rig.scheduler.cancelCount)
        assertTrue(g.rig.scheduler.attempts.isEmpty())
        assertFalse(g.model.isResuming)
    }

    @Test fun resumeAndReport_aSecondCallerWaitsForTheResumeInFlightAndReportsTrue() = gatedResume { g ->
        val first = launch { g.model.resumeIfNeeded() }
        g.provider.waitForDetailCalls(1)
        val results = mutableListOf<Boolean>()
        val second = launch { resumeAndReport(false, g.model, { results += it }, { fail("no error expected") }) }
        yield()
        assertTrue("must not report while the first resume is in flight", results.isEmpty())
        g.provider.detailWaiters[0].complete(ServiceBuilder.happyPath())
        first.join()
        second.join()
        assertEquals(listOf(true), results)
        g.rig.clock.awaitSleepCount(1)
        g.model.imOff()
    }

    @Test fun resumeAndReport_withNoRecordReportsFalse() = resumeRun(saved = null) {
        val results = mutableListOf<Boolean>()
        resumeAndReport(false, model, { results += it }, { fail("no error expected") })
        assertEquals(listOf(false), results)
    }

    @Test fun resume_pickingAndChoosingAreIgnoredWhileResuming() = gatedResume { g ->
        val resume = launch { g.model.resumeIfNeeded() }
        g.provider.waitForDetailCalls(1)
        g.model.selectFrom(g.rig.directory.station("WOK"))
        g.model.selectTo(g.rig.directory.station("BSK"))
        assertNull(g.model.from)
        assertNull(g.model.to)
        assertFalse(g.model.canStart)
        g.model.choose(ServiceBuilder.happyPath())
        assertEquals("choose made no request", 1, g.provider.detailWaiters.size)
        g.provider.detailWaiters[0].complete(ServiceBuilder.happyPath())
        resume.join()
        assertEquals(SessionPhase.Tracking, g.model.phase)
        assertEquals("WAT", g.model.from?.id)
        g.model.imOff()
    }

    @Test fun resume_racingStartLeavesOneTracker() = resumeRun {
        scripted.board = { listOf(ServiceBuilder.happyPath()) }
        permissions.statuses[PermissionKind.ALARM] = PermissionStatus.NOT_DETERMINED
        permissions.answers[PermissionKind.ALARM] = PermissionStatus.GRANTED
        model.selectFrom(directory.station("WAT"))
        model.selectTo(directory.station("BSK"))
        model.loadBoard()
        model.choose((model.board as BoardState.Loaded).services[0])
        model.setLead(15)
        coroutineScope {
            launch { model.start() }
            launch { model.resumeIfNeeded() }   // phase is Confirming: does nothing
        }
        clock.awaitSleepCount(1)
        assertEquals(SessionPhase.Tracking, model.phase)
        assertEquals("only the started session scheduled", 1, scheduler.attempts.size)
        model.imOff()
    }

    @Test fun resume_isIgnoredWhenNotSelecting() = resumeRun {
        scripted.board = { listOf(ServiceBuilder.happyPath()) }
        model.selectFrom(directory.station("WAT"))
        model.selectTo(directory.station("BSK"))
        model.loadBoard()
        model.choose((model.board as BoardState.Loaded).services[0])
        assertEquals(SessionPhase.Confirming, model.phase)
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals(record(), journeys.load())
        assertEquals(0, control.stopped)
    }

    @Test fun resume_anEtaAfterMidnightResumes() {
        val day = 86_400L
        val midnightEta = t("00:20:00").plusSeconds(day)
        val service = ServiceBuilder.service(listOf(
            ServiceBuilder.stop("WAT"),
            Stop(ServiceBuilder.station("BSK"), midnightEta, null, midnightEta, null)
        ))
        val saved = ActiveJourneyRecord(ServiceBuilder.HAPPY_PATH_ID, "WAT", "BSK", 15, t("00:05:00").plusSeconds(day), midnightEta)
        resumeRun(now = "23:30:00", saved = saved) {
            scripted.details = { service }
            model.resumeIfNeeded()
            assertEquals(SessionPhase.Tracking, model.phase)
            assertEquals(midnightEta, model.display.eta)
            clock.awaitSleepCount(1)
            assertTrue(scheduler.attempts.isEmpty())
            model.imOff()
        }
    }

    @Test fun resume_demoModeNeverResumes() = resumeRun {
        resumeUnlessDemo(isDemo = true, model = model)
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(record(), journeys.load())
        assertEquals(0, control.stopped)
    }

    @Test fun resume_realModeResumesThroughTheWiringHelper() = resumeRun {
        resumeUnlessDemo(isDemo = false, model = model)
        assertEquals(SessionPhase.Tracking, model.phase)
        clock.awaitSleepCount(1)
        model.imOff()
    }
}
