package com.trainalarm.app

import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.tracking.ActiveJourneyRecord
import com.trainalarm.app.tracking.FakeAlarmScheduler
import com.trainalarm.app.tracking.FakeClock
import com.trainalarm.app.tracking.FakeLocationSource
import com.trainalarm.app.tracking.InMemoryActiveJourneyStore
import com.trainalarm.app.tracking.ServiceBuilder
import com.trainalarm.app.tracking.TrackerEvent
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model's calls to the [BackgroundHost] seam. Unit tests of the calls only; no service runs here. */
class SessionModelBackgroundTest {
    private class RecordingHost : BackgroundHost {
        val calls = mutableListOf<String>()
        override fun start(text: String) { calls += "start:$text" }
        override fun update(text: String) { calls += "update:$text" }
        override fun stop() { calls += "stop" }
    }

    private class Provider : TrainDataProvider {
        var details: () -> Service = { ServiceBuilder.happyPath() }
        override suspend fun searchStations(query: String): List<Station> = emptyList()
        override suspend fun departureBoard(station: Station, from: Instant, callingAt: Station?): List<Service> =
            listOf(ServiceBuilder.happyPath())
        override suspend fun serviceDetails(serviceId: String, date: LocalDate): Service = details()
    }

    private class Permissions : PermissionsGateway {
        override val requiredKinds = listOf(PermissionKind.ALARM)
        override val optionalKinds = listOf(PermissionKind.LOCATION)
        override val settingsOnlyKinds = listOf(PermissionKind.BACKGROUND_LOCATION)
        val statuses = mutableMapOf(PermissionKind.ALARM to PermissionStatus.GRANTED, PermissionKind.LOCATION to PermissionStatus.GRANTED)
        override fun status(kind: PermissionKind) = statuses[kind] ?: PermissionStatus.GRANTED
        override suspend fun request(kind: PermissionKind): PermissionStatus = status(kind)
    }

    private class MemoryKeyValues : KeyValues {
        val map = mutableMapOf<String, Any>()
        override fun getString(key: String) = map[key] as? String
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String) = map[key] as? Int
        override fun putInt(key: String, value: Int) { map[key] = value }
    }

    private class Rig(scope: CoroutineScope, now: String = "07:00:00", saved: ActiveJourneyRecord? = null, scheduler: com.trainalarm.app.alarm.AlarmScheduler = FakeAlarmScheduler()) {
        val directory = StationDirectory.parse(
            """[{"crs":"WAT","name":"London Waterloo","lat":51.5031,"lon":-0.1132},{"crs":"WOK","name":"Woking","lat":51.3189,"lon":-0.5569},{"crs":"BSK","name":"Basingstoke","lat":51.2686,"lon":-1.0872}]"""
        )
        val provider = Provider()
        val host = RecordingHost()
        val permissions = Permissions()
        val clock = FakeClock(ServiceBuilder.time(now))
        val journeys = InMemoryActiveJourneyStore().also { if (saved != null) it.save(saved) }
        val model = SessionModel(provider, scheduler, directory, FakeLocationSource(), clock, permissions,
            SettingsStore(MemoryKeyValues()), scope, activeJourneys = journeys, backgroundHost = host)
        suspend fun startJourney() {
            model.selectFrom(directory.station("WAT")); model.selectTo(directory.station("BSK"))
            model.loadBoard()
            model.choose((model.board as BoardState.Loaded).services[0])
            model.setLead(15)
            model.start()
            clock.awaitSleepCount(1)
        }
    }

    private fun run(now: String = "07:00:00", saved: ActiveJourneyRecord? = null, block: suspend Rig.() -> Unit) =
        runBlocking<Unit> { Rig(this, now, saved).block() }

    private fun runWith(scheduler: com.trainalarm.app.alarm.AlarmScheduler, block: suspend Rig.() -> Unit) =
        runBlocking<Unit> { Rig(this, scheduler = scheduler).block() }

    private fun t(s: String) = ServiceBuilder.time(s)
    private fun record() = ActiveJourneyRecord(ServiceBuilder.HAPPY_PATH_ID, "WAT", "BSK", 15, t("08:37:00"), t("08:52:00"))
    // Test instants are UTC; the UI shows London time (BST, +1h) in September.
    private val text = "TrainAlarm is tracking your journey to Basingstoke, alarm at 09:37"

    @Test fun startBeginsTheHostWithTheDestinationAndAlarmTime() = run {
        startJourney()
        assertEquals(listOf("start:$text"), host.calls)
        model.imOff()
    }

    @Test fun startWithLocationNotGrantedNeverStartsTheHost() = run {
        permissions.statuses[PermissionKind.LOCATION] = PermissionStatus.DENIED
        startJourney()
        assertTrue(host.calls.isEmpty())
        model.imOff()
        assertTrue("nothing was started, so there is nothing to stop", host.calls.none { it.startsWith("start") })
    }

    @Test fun anEtaChangeUpdatesTheText() = run {
        startJourney()
        model.handle(TrackerEvent.EtaChanged(t("08:52:00"), t("09:02:00"), t("08:47:00")))
        assertEquals("update:TrainAlarm is tracking your journey to Basingstoke, alarm at 09:47", host.calls.last())
        model.imOff()
    }

    @Test fun anUnchangedTextIsNotRepeated() = run {
        startJourney()
        model.handle(TrackerEvent.EtaChanged(t("08:52:00"), t("08:52:00"), t("08:37:00")))
        assertEquals(1, host.calls.size)
        model.imOff()
    }

    @Test fun imOffStopsTheHost() = run {
        startJourney()
        model.imOff()
        assertEquals("stop", host.calls.last())
    }

    @Test fun arrivalStopsTheHost() = run {
        startJourney()
        model.handle(TrackerEvent.Arrived(t("08:52:00")))
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        assertEquals("stop", host.calls.last())
    }

    @Test fun resumeStartsTheHostWhenLocationIsGranted() = run(now = "08:00:00", saved = record()) {
        model.resumeIfNeeded()
        assertEquals(listOf("start:$text"), host.calls)
        clock.awaitSleepCount(1)
        model.imOff()
    }

    @Test fun resumeWithLocationNotGrantedNeverStartsTheHost() = run(now = "08:00:00", saved = record()) {
        permissions.statuses[PermissionKind.LOCATION] = PermissionStatus.NOT_DETERMINED
        model.resumeIfNeeded()
        assertEquals(SessionPhase.Tracking, model.phase)
        assertTrue(host.calls.none { it.startsWith("start") })
        clock.awaitSleepCount(1)
        model.imOff()
    }

    @Test fun resumeWithNoRecordStopsTheHost() = run {
        model.resumeIfNeeded()
        assertEquals(listOf("stop"), host.calls)
    }

    @Test fun resumeOfAnExpiredRecordStopsTheHost() = run(now = "09:53:00", saved = record()) {
        model.resumeIfNeeded()
        assertEquals(listOf("stop"), host.calls)
    }

    @Test fun resumeWithAFailedFetchStopsTheHostButKeepsTheRecord() = run(now = "08:00:00", saved = record()) {
        provider.details = { throw ProviderError.Network("offline") }
        model.resumeIfNeeded()
        assertEquals(listOf("stop"), host.calls)
        assertEquals(record(), journeys.load())
    }

    @Test fun resumeWithAStationMissingFromTheDirectoryStopsTheHost() = run(now = "08:00:00", saved = record().copy(destinationId = "XXX")) {
        model.resumeIfNeeded()
        assertEquals(listOf("stop"), host.calls)
    }

    /** A cancel that throws an Error, which JourneyTracker.stop() does not contain, so tracker.stop() throws. */
    private class ExplodingScheduler : com.trainalarm.app.alarm.AlarmScheduler {
        override suspend fun schedule(fireAt: Instant) {}
        override suspend fun cancel() { throw AssertionError("cancel exploded") }
    }

    @Test fun aThrowingTrackerStopStillFinishesImOffCleanup() = runWith(ExplodingScheduler()) {
        startJourney()
        try { model.imOff() } catch (e: AssertionError) { /* the Error may propagate; cleanup must already have run */ }
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
        assertEquals("stop", host.calls.last())
        assertEquals(null, journeys.load())
    }
}
