package com.trainalarm.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.trainalarm.app.alarm.AlarmScheduler
import com.trainalarm.app.model.Service
import com.trainalarm.app.model.Station
import com.trainalarm.app.model.Stop
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.provider.TrainDataProvider
import com.trainalarm.app.provider.hasCoordinate
import com.trainalarm.app.provider.nearest
import com.trainalarm.app.tracking.ActiveJourneyRecord
import com.trainalarm.app.tracking.ActiveJourneyStoring
import com.trainalarm.app.tracking.Coordinate
import com.trainalarm.app.tracking.FailureKind
import com.trainalarm.app.tracking.InMemoryActiveJourneyStore
import com.trainalarm.app.tracking.JourneyTracker
import com.trainalarm.app.tracking.LocationSource
import com.trainalarm.app.tracking.TrackerClock
import com.trainalarm.app.tracking.TrackerConfig
import com.trainalarm.app.tracking.TrackerEvent
import com.trainalarm.app.tracking.TrackerPlan
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The one holder of session state. It owns the tracker and shows what the screens need; it holds
 * no tracking logic (that is JourneyMonitor). See spec section 6.
 */
class SessionModel(
    private val provider: TrainDataProvider,
    private val scheduler: AlarmScheduler,
    private val directory: StationDirectory,
    private val location: LocationSource,
    private val clock: TrackerClock,
    private val permissions: PermissionsGateway,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val onAlarmError: (String, Throwable) -> Unit = { _, _ -> },
    private val locationControl: LocationControl? = null,
    /** Sees every tracker event before the phase guard (the field log). */
    private val onTrackerEvent: ((TrackerEvent) -> Unit)? = null,
    /** The record that lets a killed app resume the journey. In memory unless the real app passes the real store. */
    private val activeJourneys: ActiveJourneyStoring = InMemoryActiveJourneyStore(),
    /** Null where there is no battery row (the demo). */
    private val battery: BatteryOptimisation? = null,
    /** Keeps the app alive while tracking (the foreground service in the real app). A no-op by default. */
    private val backgroundHost: BackgroundHost = NoBackgroundHost
) {
    var phase: SessionPhase by mutableStateOf(SessionPhase.Selecting)
        private set
    var from: Station? by mutableStateOf(null)
        private set
    var to: Station? by mutableStateOf(null)
        private set
    var board: BoardState by mutableStateOf(BoardState.Idle)
        private set
    var confirm: ConfirmState? by mutableStateOf(null)
        private set
    var blockedPermission: PermissionKind? by mutableStateOf(null)
        private set
    var permissionWarnings: List<PermissionKind> by mutableStateOf(emptyList())
        private set
    var trackerConfig: TrackerConfig? by mutableStateOf(null)
        private set
    var display: TrackingDisplay by mutableStateOf(TrackingDisplay())
        private set
    /** The tracked train's stops, kept live by the tracker's own polls (no extra requests). Both screens read this. */
    var liveStops: List<Stop> by mutableStateOf(emptyList())
        private set

    /** True while the latest refresh could not be drawn as a route (the destination dropped out): [liveStops] keeps the last good list. */
    var routeChanged: Boolean by mutableStateOf(false)
        private set
    var isFindingNearest: Boolean by mutableStateOf(false)
        private set
    var nearestFailure: NearestFailure? by mutableStateOf(null)
        private set

    private var lastBoardLoad: Instant? = null

    /** Bumped whenever the picked stations change or a newer load starts; a late board response is dropped. */
    private var boardGeneration = 0

    /** Bumped whenever the picked stations change, the user goes back, or a newer choose starts. */
    private var chooseGeneration = 0

    /** Bumped by `start`, `returnHome` and `resumeIfNeeded`; a resume fetch from before drops its result. */
    private var resumeGeneration = 0

    /** True while `resumeIfNeeded` is fetching; picking, choosing and starting are ignored meanwhile. */
    var isResuming: Boolean by mutableStateOf(false)
        private set
    private var tracker: JourneyTracker? = null

    /** Bumped by `beginTracking`, `imOff`, `returnHome` and arrival; a refresh carrying an older token is dropped. */
    var trackerGeneration = 0
        private set
    private var trackedServiceId: String? = null
    private var eventJob: Job? = null

    // Picking

    fun search(query: String): List<Station> = directory.search(query)

    val canLoadBoard: Boolean
        get() {
            val f = from
            val t = to
            return f != null && t != null && f.id != t.id
        }

    private val isEditable: Boolean get() = (phase == SessionPhase.Selecting || phase == SessionPhase.Confirming) && !isResuming

    fun selectFrom(station: Station?) { if (isEditable) { nearestGeneration += 1; from = station; resetBoard() } }
    fun selectTo(station: Station?) { if (isEditable) { to = station; resetBoard() } }

    private fun resetBoard() {
        boardGeneration += 1
        chooseGeneration += 1
        board = BoardState.Idle
        lastBoardLoad = null
        confirm = null
        phase = SessionPhase.Selecting
    }

    /**
     * Loads the departures from `from` that call at `to`. Ignored within [BOARD_COOLDOWN_SECONDS] of
     * the last load unless [force], to protect the request budget.
     */
    suspend fun loadBoard(force: Boolean = false) {
        val f = from ?: return
        val t = to ?: return
        if (!canLoadBoard) return
        val now = clock.now()
        val last = lastBoardLoad
        if (!force && last != null && Duration.between(last, now).seconds < BOARD_COOLDOWN_SECONDS) return
        lastBoardLoad = now
        boardGeneration += 1
        val generation = boardGeneration
        board = BoardState.Loading
        val result = try {
            val services = provider.departureBoard(f, now, t)
            if (services.isEmpty()) BoardState.Empty else BoardState.Loaded(services)
        } catch (e: CancellationException) {
            if (generation == boardGeneration) board = BoardState.Idle
            throw e
        } catch (e: ProviderError.RateLimited) {
            BoardState.RateLimited
        } catch (e: ProviderError.Http) {
            if (e.code == 429) BoardState.RateLimited else BoardState.Failed(describe(e))
        } catch (e: ProviderError) {
            BoardState.Failed(describe(e))
        }
        if (generation == boardGeneration) board = result
    }

    // Confirming

    /** Fetches the tapped train's full stops once, to find the arrival at the destination. */
    suspend fun choose(service: Service) {
        if (phase != SessionPhase.Selecting || isResuming) return
        val f = from ?: return
        val t = to ?: return
        chooseGeneration += 1
        val generation = chooseGeneration
        try {
            val details = provider.serviceDetails(service.id, java.time.LocalDate.now(TimeText.london))
            if (generation != chooseGeneration || phase != SessionPhase.Selecting) return
            confirm = ConfirmState(details, arrival(details, f.id, t.id), settings.defaultLeadMinutes.value)
            blockedPermission = null
            permissionWarnings = emptyList()
            phase = SessionPhase.Confirming
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderError) {
            if (generation == chooseGeneration) board = BoardState.Failed(describe(e))
        }
    }

    fun backToSelecting() {
        chooseGeneration += 1
        confirm = null
        blockedPermission = null
        permissionWarnings = emptyList()
        phase = SessionPhase.Selecting
    }

    fun setLead(minutes: Int) {
        if (minutes !in SettingsStore.LEAD_CHOICES) return
        confirm = confirm?.copy(leadMinutes = minutes)
    }

    val alarmAt: Instant?
        get() {
            val c = confirm ?: return null
            val arrival = c.arrival ?: return null
            val lead = c.leadMinutes ?: return null
            return arrival.minusSeconds(lead * 60L)
        }

    /** The scheduler fires at once when the alarm time has passed; the confirm sheet says so. */
    val ringsStraightAway: Boolean
        get() = alarmAt?.let { !it.isAfter(clock.now()) } ?: false

    /** True from the moment `start()` begins until it returns, so a second tap during a permission prompt does nothing. */
    private var isStarting: Boolean by mutableStateOf(false)

    /** Bumped by `selectFrom`, `start` and `returnHome`; a nearest lookup from before drops its result. */
    private var nearestGeneration = 0

    val canStart: Boolean get() = phase == SessionPhase.Confirming && alarmAt != null && !isStarting && !isResuming

    // Starting and ending

    suspend fun start() {
        if (!canStart) return
        endEventCollection()   // no collector from an earlier session may outlive into this one
        isStarting = true
        nearestGeneration += 1
        resumeGeneration += 1
        try { begin() } finally { isStarting = false }
    }

    private suspend fun begin() {
        val c = confirm ?: return
        val f = from ?: return
        val t = to ?: return
        val lead = c.leadMinutes ?: return
        blockedPermission = null
        for (kind in permissions.requiredKinds) {
            var status = permissions.status(kind)
            if (status == PermissionStatus.NOT_DETERMINED) status = permissions.request(kind)
            if (status != PermissionStatus.GRANTED) { blockedPermission = kind; return }
        }
        val warnings = mutableListOf<PermissionKind>()
        for (kind in permissions.optionalKinds) {
            var status = permissions.status(kind)
            if (status == PermissionStatus.NOT_DETERMINED) status = permissions.request(kind)
            if (status != PermissionStatus.GRANTED) warnings += kind
        }
        permissionWarnings = warnings
        if (permissions.status(PermissionKind.LOCATION) == PermissionStatus.GRANTED) locationControl?.start()
        beginTracking(c.service, f, t, lead, alarmAt, warnings.contains(PermissionKind.LOCATION), resumedFire = null)
        settings.setDefaultLeadMinutes(lead)
        tracker?.start(scope)
    }

    /**
     * Builds the tracker and shows the tracking screen; shared by `start()` and `resumeIfNeeded()`.
     * The caller starts the tracker. [resumedFire] is the alarm time an earlier run already armed.
     */
    private fun beginTracking(
        service: Service, f: Station, t: Station, lead: Int, alarmAt: Instant?, locationOff: Boolean, resumedFire: Instant?
    ) {
        val config = TrackerConfig(leadTime = lead * 60.0, pollInterval = POLL_INTERVAL_SECONDS)
        trackerConfig = config
        val plan = TrackerPlan(
            boardingId = f.id,
            destinationId = t.id,
            destinationCoordinate = if (t.hasCoordinate) Coordinate(t.latitude, t.longitude) else null,
            config = config
        )
        trackerGeneration += 1
        val token = trackerGeneration
        trackedServiceId = service.id
        liveStops = service.journey.stops
        routeChanged = false
        // The wrapper runs inside the tracker's coroutine, which is on the model's scope (Main in the app).
        val stopsProvider = StopsReportingProvider(provider, service.id) { serviceRefreshed(it, token) }
        val newTracker = JourneyTracker(
            plan, service, stopsProvider, location, ReportingScheduler(scheduler) { alarmScheduled(it) }, clock, onAlarmError, resumedFire
        )
        tracker = newTracker
        val destination = destinationStop(service, f.id, t.id)
        display = TrackingDisplay(
            eta = destination?.bestArrival,
            scheduledArrival = destination?.scheduledArrival,
            alarmAt = alarmAt,
            locationOff = locationOff
        )
        testAlarm = TestAlarmState.Idle
        phase = SessionPhase.Tracking
        eventJob = scope.launch { newTracker.events.collect { handle(it) } }
        // Only with location allowed: a location foreground service started without it throws on Android 14+.
        if (!locationOff) {
            lastBackgroundText = backgroundText()
            lastBackgroundText?.let { backgroundHost.start(it) }
        }
    }

    private var lastBackgroundText: String? = null

    private fun backgroundText(): String? {
        val destination = to?.name ?: return null
        val alarm = display.alarmAt?.let { TimeText.clock(it).plain } ?: return "TrainAlarm is tracking your journey to $destination"
        return "TrainAlarm is tracking your journey to $destination, alarm at $alarm"
    }

    /** Tells the host the new text, only while it runs and only when the text changed. */
    private fun refreshBackground() {
        val previous = lastBackgroundText ?: return
        val text = backgroundText() ?: return
        if (text == previous) return
        lastBackgroundText = text
        backgroundHost.update(text)
    }

    private fun stopBackground() {
        lastBackgroundText = null
        backgroundHost.stop()
    }

    // Resuming

    /**
     * Picks a journey up again after the app was killed (spec "Resume"). Does nothing unless the home screen
     * is showing. Never prompts for anything; failures keep the record and stay home.
     */
    suspend fun resumeIfNeeded() {
        if (phase != SessionPhase.Selecting || isResuming) return
        val record = activeJourneys.load()
        if (record == null) { locationControl?.stop(); stopBackground(); return }
        val now = clock.now()
        val expiry = (record.eta ?: record.alarmAt).plusSeconds(RESUME_EXPIRY_SECONDS)
        if (now.isAfter(expiry) || !record.alarmAt.isAfter(now)) {
            activeJourneys.clear()      // expired, or the OS already delivered the alarm: never ring twice
            locationControl?.stop()
            stopBackground()
            return
        }
        resumeGeneration += 1
        val generation = resumeGeneration
        isResuming = true
        try {
            val details = try {
                provider.serviceDetails(record.serviceId, now.atZone(TimeText.london).toLocalDate())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stopBackground()
                return   // any other failure keeps the record and stays home (spec rule 4); never crash the launch
            }
            if (generation != resumeGeneration || phase != SessionPhase.Selecting) return
            val f = directory.station(record.boardingId)
            val t = directory.station(record.destinationId)
            if (f == null || t == null) { stopBackground(); return }
            endEventCollection()
            val locationGranted = permissions.status(PermissionKind.LOCATION) == PermissionStatus.GRANTED
            if (locationGranted) locationControl?.start()
            from = f
            to = t
            confirm = ConfirmState(details, arrival(details, f.id, t.id), record.leadMinutes)
            beginTracking(details, f, t, record.leadMinutes, record.alarmAt, !locationGranted, resumedFire = record.alarmAt)
            tracker?.start(scope)
        } finally {
            isResuming = false
        }
    }

    /** Stops the tracker, cancels the alarm and ends the session. */
    suspend fun imOff() {
        endEventCollection()
        trackerGeneration += 1   // a poll still in flight must not touch the stops after this
        activeJourneys.clear()   // first, so nothing below (not even a throwing stop) can leave a record behind
        resumeGeneration += 1    // an in-flight resume must not start a tracker after this
        val current = tracker
        try {
            if (current != null) {
                current.stop()
            } else {
                // No tracker (e.g. "I'm off" after a process restart): its stop() would have cancelled the alarm, so do it here.
                try { scheduler.cancel() } catch (e: CancellationException) { throw e } catch (e: Exception) { onAlarmError("cancel", e) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onAlarmError("stop", e)
        } finally {
            // Whatever the stop did, the session still ends cleanly.
            tracker = null
            locationControl?.stop()
            stopBackground()
            end(EndReason.IM_OFF)
        }
    }

    /** Every route to `Ended` goes through here, so the saved journey can never outlive the session. */
    private fun end(reason: EndReason) {
        trackerGeneration += 1
        activeJourneys.clear()
        stopBackground()
        phase = SessionPhase.Ended(reason)
    }

    /** Back to the empty picker after the session has ended. */
    fun returnHome() {
        endEventCollection()
        nearestGeneration += 1
        resumeGeneration += 1
        boardGeneration += 1
        chooseGeneration += 1
        board = BoardState.Idle
        lastBoardLoad = null
        confirm = null
        blockedPermission = null
        permissionWarnings = emptyList()
        display = TrackingDisplay()
        trackerGeneration += 1
        trackedServiceId = null
        liveStops = emptyList()
        routeChanged = false
        phase = SessionPhase.Selecting
    }

    // Nearest station

    /**
     * The "Nearest" chip. Asks for location only now, never re-prompts a refusal, fills From with
     * the closest station, and stops the GPS again.
     */
    suspend fun useNearestStation() {
        if (!isEditable || isFindingNearest) return
        nearestGeneration += 1
        val generation = nearestGeneration
        isFindingNearest = true
        nearestFailure = null
        var startedGps = false
        try {
            var status = permissions.status(PermissionKind.LOCATION)
            if (status == PermissionStatus.NOT_DETERMINED) status = permissions.request(PermissionKind.LOCATION)
            if (generation != nearestGeneration) return
            if (status != PermissionStatus.GRANTED) {
                nearestFailure = NearestFailure.PERMISSION_DENIED
                return
            }
            locationControl?.start()
            startedGps = true
            val maxAge = TrackerConfig(leadTime = 0.0, pollInterval = POLL_INTERVAL_SECONDS).maxFixAge
            for (attempt in 0..FIX_WAIT_ATTEMPTS) {
                if (generation != nearestGeneration) return
                val fix = location.latestFix()
                val fresh = fix?.takeIf {
                    it.accuracy.isFinite() && Duration.between(it.timestamp, clock.now()).toMillis() / 1000.0 <= maxAge
                }
                val station = fresh?.let { directory.nearest(it.latitude, it.longitude) }
                if (station != null) {
                    selectFrom(station)
                    return
                }
                if (attempt == FIX_WAIT_ATTEMPTS) break
                clock.sleep(FIX_WAIT_INTERVAL_SECONDS)
            }
            if (generation != nearestGeneration) return
            nearestFailure = NearestFailure.NO_FIX
        } finally {
            isFindingNearest = false
            // Only stop a GPS this lookup started, and never one a starting or running session now owns.
            if (startedGps && isEditable && !isStarting) locationControl?.stop()
        }
    }

    // Tracker events

    /**
     * Applies one tracker event (spec section 6). Events are state transitions, so a repeat changes
     * nothing, and events after the session ended are ignored.
     */
    suspend fun handle(event: TrackerEvent) {
        onTrackerEvent?.invoke(event)
        if (phase != SessionPhase.Tracking && phase != SessionPhase.Ringing) return
        when (event) {
            is TrackerEvent.EtaChanged -> {
                display = display.copy(
                    eta = event.newEta, alarmAt = event.fireAt, isEstimated = false, estimateSource = null, alarmNotSet = false
                )
                refreshBackground()
            }
            is TrackerEvent.EtaEstimated -> display = display.copy(
                eta = event.eta, isEstimated = true, estimateSource = event.source
            )
            is TrackerEvent.DestinationLost -> display = display.copy(destinationDropped = true)
            is TrackerEvent.ServiceCancelled -> display = display.copy(cancelled = true)
            is TrackerEvent.DestinationRestored -> display = display.copy(
                destinationDropped = false, cancelled = false, eta = event.newEta ?: display.eta
            )
            is TrackerEvent.FeedLost -> display = display.copy(
                feedLost = true, lastGoodAt = event.lastGoodAt, rateLimited = event.kind == FailureKind.Http(429)
            )
            is TrackerEvent.FeedRecovered -> display = display.copy(
                feedLost = false,
                rateLimited = false,
                eta = event.freshEta ?: display.eta,
                isEstimated = if (event.freshEta != null) false else display.isEstimated,
                estimateSource = if (event.freshEta != null) null else display.estimateSource
            )
            is TrackerEvent.AlarmSchedulingFailed -> display = display.copy(alarmNotSet = true)
            is TrackerEvent.Arrived -> {
                tracker?.stop()
                tracker = null
                locationControl?.stop()
                end(EndReason.ARRIVED)
                endEventCollection()   // last: this runs inside the collector, so the end-of-session work above must finish first
            }
        }
    }

    /** Cancels and forgets the tracker event collector, so a stopped tracker's buffered events cannot reach a later session. */
    private fun endEventCollection() {
        eventJob?.cancel()
        eventJob = null
    }

    /** Called by the platform when the alarm starts ringing (Task 14). */
    fun alarmRang() {
        if (phase == SessionPhase.Tracking) phase = SessionPhase.Ringing
    }

    /**
     * The scheduler accepted [fireAt], so the alarm is armed whatever failed before. The tracker announces
     * nothing when a retry succeeds on an unchanged ETA, so the model learns it here.
     */
    private fun alarmScheduled(fireAt: Instant) {
        if (phase != SessionPhase.Tracking && phase != SessionPhase.Ringing) return
        display = display.copy(alarmAt = fireAt, alarmNotSet = false)
        refreshBackground()
        val c = confirm
        val f = from
        val t = to
        val lead = c?.leadMinutes
        if (c != null && f != null && t != null && lead != null) {
            activeJourneys.save(ActiveJourneyRecord(c.service.id, f.id, t.id, lead, fireAt, display.eta))
        }
    }

    /**
     * A poll for the tracked train succeeded. Ignored for a stale token, another service, or a session that is not running.
     * Unchanged stops are not assigned (no republish); stops that would not draw as a route keep the last good list.
     */
    fun serviceRefreshed(service: Service, token: Int) {
        if (token != trackerGeneration || service.id != trackedServiceId) return
        if (phase != SessionPhase.Tracking && phase != SessionPhase.Ringing) return
        val f = from ?: return
        val t = to ?: return
        val stops = service.journey.stops
        if (RouteTimeline.make(stops, f.id, t.id, clock.now()) == null) {
            if (!routeChanged) routeChanged = true
            return
        }
        if (routeChanged) routeChanged = false
        if (stops != liveStops) liveStops = stops
    }

    /** Passes every call through and reports each success to the model. */
    private class ReportingScheduler(private val base: AlarmScheduler, private val onScheduled: (Instant) -> Unit) : AlarmScheduler {
        override suspend fun schedule(fireAt: Instant) {
            base.schedule(fireAt)
            onScheduled(fireAt)
        }

        override suspend fun cancel() = base.cancel()
    }

    // Settings

    /** Bumped whenever the permission picture may have changed, so the Settings screen re-reads it. */
    var permissionRevision: Int by mutableStateOf(0)
        private set
    var testAlarm: TestAlarmState by mutableStateOf(TestAlarmState.Idle)
        private set

    /** Every permission this platform asks for: the required ones first. */
    val settingsPermissionKinds: List<PermissionKind> get() = permissions.requiredKinds + permissions.optionalKinds + permissions.settingsOnlyKinds

    fun permissionStatus(kind: PermissionKind): PermissionStatus =
        permissionRevision.let { permissions.status(kind) }   // reading the revision re-renders a screen after a refresh

    fun refreshPermissions() { permissionRevision += 1 }

    /** True when the OS lets the app run unrestricted in the background; null when there is no battery row. */
    val batteryUnrestricted: Boolean? get() = permissionRevision.let { battery?.isIgnoringOptimisations() }

    fun openBatterySettings(): Boolean = battery?.openSettings() ?: false

    suspend fun requestPermission(kind: PermissionKind) {
        permissions.request(kind)
        refreshPermissions()
    }

    /** The scheduler holds one alarm, so a test alarm is only allowed before a journey starts. */
    val canTestAlarm: Boolean get() = phase == SessionPhase.Selecting || phase == SessionPhase.Confirming

    /** Called when Settings appears: drops a note about a test alarm that has already rung, or one that failed. */
    fun refreshTestAlarm() {
        val state = testAlarm
        if (state is TestAlarmState.Failed || (state is TestAlarmState.Scheduled && !state.at.isAfter(clock.now()))) {
            testAlarm = TestAlarmState.Idle
        }
    }

    suspend fun scheduleTestAlarm() {
        if (!canTestAlarm) return
        val fireAt = clock.now().plusSeconds(TEST_ALARM_DELAY_SECONDS)
        testAlarm = try {
            scheduler.schedule(fireAt)
            TestAlarmState.Scheduled(fireAt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TestAlarmState.Failed
        }
    }

    companion object {
        const val FIX_WAIT_ATTEMPTS = 10
        const val FIX_WAIT_INTERVAL_SECONDS = 0.5
        const val BOARD_COOLDOWN_SECONDS = 20L

        /** A saved journey is dropped this long after the train was due. */
        const val RESUME_EXPIRY_SECONDS = 3600L

        /** Polling every 45 s would use about 80 of RTT's 100 requests an hour. Stopgap until a proxy exists. */
        const val POLL_INTERVAL_SECONDS = 60.0

        /** The stop at [toId] after the boarding stop [fromId]; null if the train does not call there. */
        fun destinationStop(service: Service, fromId: String, toId: String): Stop? {
            val stops = service.journey.stops
            val boardIndex = stops.indexOfFirst { it.station.id == fromId }
            if (boardIndex < 0) return null
            return stops.drop(boardIndex + 1).firstOrNull { it.station.id == toId }
        }

        fun arrival(service: Service, fromId: String, toId: String): Instant? =
            destinationStop(service, fromId, toId)?.bestArrival

        private fun describe(error: ProviderError): String = when (error) {
            is ProviderError.Network -> "Can't reach the train data. Check your connection and try again."
            is ProviderError.Http -> "The train data service returned an error (${error.code}). Try again in a moment."
            is ProviderError.RateLimited -> "The train data service returned an error (429). Try again in a moment."
            is ProviderError.Malformed -> "The train data was not in the expected form."
            is ProviderError.NotImplemented -> "Something went wrong loading trains. Try again."
        }
    }
}
