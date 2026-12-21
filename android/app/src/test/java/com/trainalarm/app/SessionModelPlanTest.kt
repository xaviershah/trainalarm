package com.trainalarm.app

import com.trainalarm.app.model.Station
import com.trainalarm.app.planning.*
import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import com.trainalarm.app.tracking.FakeAlarmScheduler
import com.trainalarm.app.tracking.FakeClock
import com.trainalarm.app.tracking.FakeLocationSource
import com.trainalarm.app.tracking.InMemoryActiveJourneyStore
import com.trainalarm.app.tracking.PlanRef
import com.trainalarm.app.tracking.ServiceBuilder
import com.trainalarm.app.tracking.TrackerEvent
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionModelPlanTest {
    private class PlanPermissions : PermissionsGateway {
        override var requiredKinds = listOf(PermissionKind.ALARM)
        override var optionalKinds = listOf(PermissionKind.LOCATION)
        override val settingsOnlyKinds = listOf(PermissionKind.BACKGROUND_LOCATION)
        override fun status(kind: PermissionKind) = PermissionStatus.GRANTED
        override suspend fun request(kind: PermissionKind) = PermissionStatus.GRANTED
    }

    private class H(parent: CoroutineScope) {
        val job: Job = SupervisorJob(parent.coroutineContext[Job])
        val scope = CoroutineScope(parent.coroutineContext + job)
        val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
        val provider = PlanProvider()
        val planner = FakePlanner()
        val recents = InMemoryRecentSearchStore()
        val history = InMemoryJourneyHistoryStore()
        val clock = FakeClock(ServiceBuilder.time("07:30:00"))
        val saved = InMemorySavedJourneyStore(now = { clock.now() })
        val progress = InMemoryPlanProgressStore(now = { clock.now() })
        val active = InMemoryActiveJourneyStore()
        val legA = PlannedLeg.Train("WAT", "WOK", ServiceBuilder.time("08:00:00"), ServiceBuilder.time("08:23:00"), "SWR", "Woking", "20260913_08:00_gb-national-rail_AAA_1")
        val legB = PlannedLeg.Train("WOK", "BSK", ServiceBuilder.time("08:30:00"), ServiceBuilder.time("08:47:00"), "SWR", "Basingstoke", "20260913_08:30_gb-national-rail_BBB_1")
        val journey = PlanFixtures.journey(legA, PlanFixtures.change("WOK", 7), legB)
        val model = makeModel()

        init {
            planner.handler = { q, _ -> PlanPage(listOf(journey), null, PageToken("L", q), 0) }
            provider.details["AAA:2026-09-13"] = { PlanServices.forLeg(legA, "AAA:2026-09-13", directory) }
            provider.details["BBB:2026-09-13"] = { PlanServices.forLeg(legB, "BBB:2026-09-13", directory) }
        }

        fun makeModel(withPlanner: Boolean = true) = SessionModel(
            provider, FakeAlarmScheduler(), directory, FakeLocationSource(), clock, PlanPermissions(), SettingsStore(PlanFixtures.MemoryKeyValues()), scope,
            activeJourneys = active,
            planning = PlanningDependencies(if (withPlanner) planner else null, saved, recents, history, progress)
        )
        fun pick(m: SessionModel = model) { m.setPlanFrom(directory.station("WAT")); m.setPlanTo(directory.station("BSK")) }
        suspend fun arrive(m: SessionModel = model) = m.handle(TrackerEvent.Arrived(clock.now()))
        suspend fun startLeg(index: Int) { model.trackLeg(journey, index); model.setLead(10); model.start() }
        var heldGate: CompletableDeferred<Unit>? = null
        suspend fun waitUntil(condition: () -> Boolean) = withTimeout(2_000) { while (!condition()) yield() }
    }

    private fun run(block: suspend H.() -> Unit) = runBlocking<Unit> {
        val h = H(this)
        try { h.block() } finally { h.job.cancelAndJoin() }
    }

    @Test fun searchRecordsRecentsAndShowsTheJourneys() = run {
        pick(); model.searchPlans()
        val state = model.planState as PlanState.Loaded
        assertEquals(listOf(journey), state.journeys)
        assertNotNull(state.later)
        assertEquals(listOf(StationPair("WAT", "BSK")), recents.load())
        assertEquals(PlanWhen.Now, planner.calls.first().first.timing)
    }

    @Test fun fromEqualToOrAStationWithoutCoordinatesCannotSearch() = run {
        model.setPlanFrom(directory.station("WAT")); model.setPlanTo(directory.station("WAT"))
        assertFalse(model.canSearchPlans)
        model.setPlanTo(Station("XXX", "Nowhere", 0.0, 0.0))
        assertFalse(model.canSearchPlans)
        model.searchPlans()
        assertTrue(planner.calls.isEmpty())
    }

    @Test fun aStaleSearchResponseIsDropped() = run {
        val gate = CompletableDeferred<Unit>()
        planner.handler = { _, _ -> gate.await(); PlanPage(listOf(journey), null, null, 0) }
        pick()
        val first = scope.launch { model.searchPlans() }
        waitUntil { model.planState == PlanState.Loading }
        model.setPlanTo(directory.station("WOK"))
        assertEquals(PlanState.Idle, model.planState)
        gate.complete(Unit); first.join()
        assertEquals(PlanState.Idle, model.planState)
    }

    @Test fun aStalePagingResponseIsDropped() = run {
        pick(); model.searchPlans()
        val gate = CompletableDeferred<Unit>()
        planner.handler = { _, _ -> gate.await(); PlanPage(listOf(PlanFixtures.direct()), null, null, 0) }
        val paging = scope.launch { model.loadMorePlans(earlier = false) }
        waitUntil { model.isPagingPlans }
        model.setPlanFrom(directory.station("RDG"))
        gate.complete(Unit); paging.join()
        assertEquals(PlanState.Idle, model.planState)
        assertFalse(model.isPagingPlans)
    }

    @Test fun leavingThePlanScreenDropsALateResponse() = run {
        val gate = CompletableDeferred<Unit>()
        planner.handler = { _, _ -> gate.await(); PlanPage(listOf(journey), null, null, 0) }
        pick()
        val search = scope.launch { model.searchPlans() }
        waitUntil { model.planState == PlanState.Loading }
        model.leavePlanScreen()
        assertEquals(PlanState.Idle, model.planState)
        gate.complete(Unit); search.join()
        assertEquals(PlanState.Idle, model.planState)
        assertTrue(recents.load().isEmpty())
    }

    @Test fun pagingAppendsLaterJourneysWithoutDuplicates() = run {
        pick(); model.searchPlans()
        val next = PlanFixtures.direct("WAT", "BSK", legA.departure.plusSeconds(1800), 30, "N1")
        planner.handler = { _, _ -> PlanPage(listOf(journey, next), null, null, 0) }
        model.loadMorePlans(earlier = false)
        val state = model.planState as PlanState.Loaded
        assertEquals(listOf(journey, next), state.journeys)
        assertNull(state.later)
        assertEquals("L", planner.calls.last().second?.cursor)
    }

    @Test fun emptyResultAndFailuresAreStates() = run {
        pick()
        planner.handler = { _, _ -> PlanPage(emptyList(), null, null, 0) }
        model.searchPlans(); assertEquals(PlanState.Empty, model.planState)
        planner.handler = { _, _ -> throw ProviderError.Network("offline") }
        model.searchPlans(); assertTrue(model.planState is PlanState.Failed)
        planner.handler = { _, _ -> throw ProviderError.RateLimited(5) }
        model.searchPlans(); assertEquals(PlanState.RateLimited, model.planState)
        planner.handler = { _, _ -> throw ProviderError.Http(429) }
        model.searchPlans(); assertEquals(PlanState.RateLimited, model.planState)
    }

    @Test fun aPlannerFailureCanFallBackToTheLiveBoard() = run {
        pick()
        planner.handler = { _, _ -> throw ProviderError.Http(500) }
        model.searchPlans()
        provider.boardResult = { listOf(PlanServices.forLeg(legA, "AAA:2026-09-13", directory)) }
        model.showLiveDepartures()
        assertEquals("WAT", model.from?.id); assertEquals("BSK", model.to?.id)
        assertTrue(model.board is BoardState.Loaded)
    }

    @Test fun trackLegMatchesAndMovesToConfirmingWithoutASecondFetch() = run {
        pick(); model.searchPlans()
        model.trackLeg(journey, 0)
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals("AAA:2026-09-13", model.confirm?.service?.id)
        assertEquals("WAT", model.from?.id); assertEquals("WOK", model.to?.id)
        assertEquals(listOf("AAA:2026-09-13"), provider.detailCalls)
        assertEquals(0, model.followedLegIndex)
    }

    @Test fun trackLegIsIgnoredWhileConfirming() = run {
        model.trackLeg(journey, 0)
        model.trackLeg(journey, 2)
        assertEquals(0, model.followedLegIndex)
        assertEquals(listOf("AAA:2026-09-13"), provider.detailCalls)
    }

    @Test fun trackLegFailuresKeepThePlanScreenAndSayWhy() = run {
        provider.details.clear(); provider.boardResult = { emptyList() }
        model.trackLeg(journey, 0)
        assertEquals(SessionPhase.Selecting, model.phase); assertEquals(PlanText.LEG_NOT_FOUND, model.matchMessage)
        clock.tick(21.0)
        provider.boardResult = { throw ProviderError.RateLimited(9) }      // the first miss disabled the UID route, so the board answers now
        model.trackLeg(journey, 0)
        assertEquals(PlanText.LEG_RATE_LIMITED, model.matchMessage)
        clock.tick(21.0)
        val tomorrow = PlanFixtures.journey(legA.copy(departure = legA.departure.plusSeconds(86_400), arrival = legA.arrival.plusSeconds(86_400), tripId = "20260914_08:00_gb-national-rail_ZZZ_1"))
        model.trackLeg(tomorrow, 0)
        assertEquals(PlanText.LEG_NOT_TODAY, model.matchMessage)
        assertNull(model.matchBlockedUntil)
        assertFalse(model.isMatching)
    }

    @Test fun aFailedOrRateLimitedMatchCoolsDownForTwentySecondsOrRetryAfter() = run {
        provider.details.clear(); provider.boardResult = { emptyList() }
        model.trackLeg(journey, 0)
        val calls = provider.totalCalls
        assertFalse(model.canTrackLeg(clock.now()))
        model.trackLeg(journey, 0)
        assertEquals(calls, provider.totalCalls)
        clock.tick(20.0)
        assertTrue(model.canTrackLeg(clock.now()))
        provider.boardResult = { throw ProviderError.RateLimited(90) }     // the UID route is already disabled by the first miss
        model.trackLeg(journey, 0)
        clock.tick(60.0)
        assertFalse(model.canTrackLeg(clock.now()))
        clock.tick(31.0)
        assertTrue(model.canTrackLeg(clock.now()))
    }

    @Test fun aDoubleTapOnTrackLegMatchesOnce() = run {
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate
        val first = scope.launch { model.trackLeg(journey, 0) }
        waitUntil { model.isMatching }
        model.trackLeg(journey, 0)                   // ignored
        gate.complete(Unit); first.join()
        assertEquals(listOf("AAA:2026-09-13"), provider.detailCalls)
        assertEquals(SessionPhase.Confirming, model.phase)
    }

    @Test fun theTwoLegFlowWritesOneHistoryEntryAndTheOfferSurvivesReturnHome() = run {
        pick(); model.searchPlans()
        startLeg(0)
        waitUntil { active.load() != null }
        assertEquals(PlanRef(journey.id, 0), active.load()?.planRef)
        assertEquals(PlanProgress(journey, 2), progress.load())
        assertNull(model.nextOffer)
        arrive()
        assertEquals(2, model.nextOffer?.legIndex)
        assertEquals(legB.departure, model.nextOffer?.departure)
        assertTrue(history.load().isEmpty())
        model.returnHome()
        assertEquals(2, model.nextOffer?.legIndex)
        model.trackNextOffer()
        assertEquals(SessionPhase.Confirming, model.phase); assertEquals("BSK", model.to?.id)
        assertNull(model.nextOffer)
        model.setLead(10); model.start()
        assertEquals(PlanProgress(journey, null), progress.load())
        arrive()
        assertNull(model.nextOffer); assertNull(progress.load())
        assertEquals(1, history.load().size)
        assertEquals(1, history.load().first().changes)
        assertEquals("WAT", history.load().first().from); assertEquals("BSK", history.load().first().to)
    }

    @Test fun trackNextOfferWorksStraightFromTheEndedScreen() = run {
        startLeg(0); arrive()
        assertEquals(SessionPhase.Ended(EndReason.ARRIVED), model.phase)
        model.trackNextOffer()
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals("BBB:2026-09-13", model.confirm?.service?.id)
    }

    @Test fun aPlainJourneyArrivalWritesHistoryToo() = run {
        model.selectFrom(directory.station("WAT")); model.selectTo(directory.station("WOK"))
        val service = PlanServices.forLeg(legA, "AAA:2026-09-13", directory)
        provider.boardResult = { listOf(service) }
        model.loadBoard(); model.choose(service)
        model.setLead(10); model.start()
        arrive()
        assertEquals(1, history.load().size)
        assertEquals(0, history.load().first().changes)
        assertNull(model.nextOffer)
    }

    @Test fun savingTwiceKeepsOneAndUnsaveRemoves() = run {
        model.save(journey); model.save(journey)
        assertEquals(listOf(journey), model.saved)
        model.unsave(journey.id)
        assertTrue(model.saved.isEmpty())
    }

    @Test fun imOffClearsTheOfferAndTheProgressAndWritesNoHistory() = run {
        startLeg(0); arrive()
        assertNotNull(model.nextOffer)
        model.imOff()
        assertNull(model.nextOffer); assertNull(progress.load())
        model.reloadPlanStores()
        assertNull(model.nextOffer)
        assertTrue(history.load().isEmpty())
    }

    @Test fun aKilledAndResumedLegAdvancesThroughThePlanReference() = run {
        startLeg(0)
        waitUntil { active.load() != null }
        val relaunched = makeModel()
        relaunched.resumeIfNeeded()
        assertEquals(SessionPhase.Tracking, relaunched.phase)
        assertEquals(journey, relaunched.followed); assertEquals(0, relaunched.followedLegIndex)
        arrive(relaunched)
        assertEquals(2, relaunched.nextOffer?.legIndex)
    }

    @Test fun anOfferSurvivesAKillAfterArrivalAndExpiresAnHourAfterTheNextDeparture() = run {
        startLeg(0); arrive()
        val relaunched = makeModel()
        assertEquals(2, relaunched.nextOffer?.legIndex)
        clock.tick(2 * 3600.0 + 1)
        relaunched.reloadPlanStores()
        assertNull(relaunched.nextOffer)
    }

    @Test fun aFailedMatchOfTheNextTrainKeepsTheOffer() = run {
        startLeg(0); arrive()
        provider.details.remove("BBB:2026-09-13"); provider.boardResult = { emptyList() }
        model.trackNextOffer()
        assertEquals(PlanText.LEG_NOT_FOUND, model.matchMessage)
        assertEquals(2, model.nextOffer?.legIndex)
        assertTrue(model.phase != SessionPhase.Confirming)
    }

    @Test fun dismissClearsTheOfferForGood() = run {
        startLeg(0); arrive()
        model.dismissOffer()
        assertNull(model.nextOffer); assertNull(progress.load())
        model.reloadPlanStores()
        assertNull(model.nextOffer)
    }

    @Test fun returnHomeRestoresTheLivePairAndClearsThePlan() = run {
        model.selectFrom(directory.station("RDG")); model.selectTo(directory.station("PAD"))
        pick(); model.searchPlans()
        model.selectJourney(journey)
        startLeg(0); arrive()
        model.returnHome()
        assertEquals("RDG", model.from?.id); assertEquals("PAD", model.to?.id)
        assertNull(model.followed); assertNull(model.selectedJourney); assertNull(model.matchMessage)
        assertEquals(SessionPhase.Selecting, model.phase)
    }

    @Test fun againRefillsThePlanQueryFromAHistoryEntry() = run {
        val entry = HistoryEntry("RDG", "PAD", legA.departure, legA.arrival, 0, legA.arrival)
        model.setPlanWhen(PlanWhen.DepartAt(legA.departure))
        model.again(entry)
        assertEquals("RDG", model.planFrom?.id); assertEquals("PAD", model.planTo?.id)
        assertEquals(PlanWhen.Now, model.planWhen)
        assertEquals(PlanState.Idle, model.planState)
        assertTrue(model.canSearchPlans)
    }

    @Test fun recentStationsAreDerivedFromRecentsWithoutRepeats() = run {
        recents.record(StationPair("RDG", "PAD")); recents.record(StationPair("WAT", "RDG"))
        model.reloadPlanStores()
        assertEquals(listOf("WAT", "RDG", "PAD"), model.recentStations.map { it.id })
    }

    @Test fun thePlatformLookupIsBestEffortAndCapped() = run {
        provider.details["BBB:2026-09-13"] = {
            val s = PlanServices.forLeg(legB, "BBB:2026-09-13", directory)
            s.copy(journey = s.journey.copy(stops = s.journey.stops.mapIndexed { i, st -> if (i == 0) st.copy(platform = "3") else st }))
        }
        startLeg(0); arrive()
        waitUntil { model.nextOffer?.platform == "3" }
        assertEquals(1, provider.detailCalls.count { it.startsWith("BBB") })
        assertTrue(provider.boardCalls.isEmpty())
    }

    @Test fun aRateLimitedPlatformLookupStartsTheCooldownAndLeavesTheOffer() = run {
        provider.details["BBB:2026-09-13"] = { throw ProviderError.RateLimited(null) }
        startLeg(0); arrive()
        waitUntil { model.matchBlockedUntil != null }
        assertEquals(2, model.nextOffer?.legIndex); assertNull(model.nextOffer?.platform)
        val calls = provider.totalCalls
        model.trackNextOffer()
        assertEquals(calls, provider.totalCalls)
    }

    @Test fun noPlannerMeansNoPlanFlow() = run {
        val plain = makeModel(withPlanner = false)
        assertFalse(plain.hasPlanner)
        plain.setPlanFrom(directory.station("WAT")); plain.setPlanTo(directory.station("BSK"))
        assertFalse(plain.canSearchPlans)
        plain.searchPlans()
        assertEquals(PlanState.Idle, plain.planState)
        assertTrue(planner.calls.isEmpty())
    }

    // Review fixes (mirror the iOS review): reset, resume, platform lookup guards

    @Test fun changingThePairWhileConfirmingALegClearsTheFollowedState() = run {
        model.trackLeg(journey, 0)
        assertEquals(0, model.followedLegIndex)
        model.selectFrom(directory.station("RDG"))
        assertNull(model.followed); assertNull(model.followedLegIndex)
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals("RDG", model.from?.id)
    }

    @Test fun backToSelectingRestoresThePreTrackPairAndTheOffer() = run {
        model.selectFrom(directory.station("RDG")); model.selectTo(directory.station("PAD"))
        startLeg(0); arrive()
        model.returnHome()
        model.trackNextOffer()
        assertEquals(SessionPhase.Confirming, model.phase); assertNull(model.nextOffer)
        model.backToSelecting()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals("RDG", model.from?.id); assertEquals("PAD", model.to?.id)
        assertNull(model.followed); assertNull(model.followedLegIndex)
        assertEquals(2, model.nextOffer?.legIndex)
    }

    @Test fun anExpiredRecordOnRelaunchStillShowsTheNextTrainOffer() = run {
        startLeg(0)
        waitUntil { active.load() != null }
        val relaunched = makeModel()                              // killed mid-leg-1
        assertNull(relaunched.nextOffer)                          // the active record hides it for now
        clock.tick(3600.0)                                        // past the alarm: the resume is dropped
        relaunched.resumeIfNeeded()
        assertNull(active.load())
        assertEquals(2, relaunched.nextOffer?.legIndex)
    }

    @Test fun trackLegIsIgnoredWhileTrackingAndRinging() = run {
        startLeg(0)
        assertEquals(SessionPhase.Tracking, model.phase)
        val calls = provider.totalCalls
        model.trackLeg(journey, 2)
        assertEquals(calls, provider.totalCalls); assertEquals(0, model.followedLegIndex)
        model.alarmRang()
        assertEquals(SessionPhase.Ringing, model.phase)
        model.trackLeg(journey, 2)
        assertEquals(calls, provider.totalCalls); assertEquals(0, model.followedLegIndex)
    }

    @Test fun aLateMatchIsDroppedWhenThePhaseChangedDuringTheAwait() = run {
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate; provider.gateIgnoresCancellation = true
        val first = scope.launch { model.trackLeg(journey, 0) }
        waitUntil { model.isMatching }
        model.imOff()                                             // phase is now Ended
        gate.complete(Unit); first.join()
        assertEquals(SessionPhase.Ended(EndReason.IM_OFF), model.phase)
        assertNull(model.confirm); assertNull(model.followed)
        assertFalse(model.isMatching)
    }

    /** Arrives on leg 1 with the next train's lookup held open at the gate and answering 429 when released. */
    private suspend fun H.arriveWithAHeldRateLimitedLookup(): Pair<Job?, Int> {
        startLeg(0)
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate; provider.gateIgnoresCancellation = true
        heldGate = gate
        provider.details["BBB:2026-09-13"] = { throw ProviderError.RateLimited(null) }
        arrive()
        waitUntil { provider.detailCalls.any { it.startsWith("BBB") } }
        return model.platformFillJob to provider.totalCalls
    }

    @Test fun anInvalidatedLookupByImOffWritesNothingAndStartsNoCooldown() = run {
        val (fill, calls) = arriveWithAHeldRateLimitedLookup()
        model.imOff()
        heldGate!!.complete(Unit); fill?.join()
        assertNull(model.nextOffer)
        assertNull(model.matchBlockedUntil)                       // the late 429 is not allowed to start a cooldown
        assertTrue(model.canTrackLeg(clock.now()))
        assertEquals(calls, provider.totalCalls)
    }

    @Test fun anInvalidatedLookupByDismissStartsNoCooldown() = run {
        val (fill, calls) = arriveWithAHeldRateLimitedLookup()
        model.dismissOffer()
        heldGate!!.complete(Unit); fill?.join()
        assertNull(model.matchBlockedUntil)
        assertTrue(model.canTrackLeg(clock.now()))
        assertEquals(calls, provider.totalCalls)
    }

    @Test fun aSuccessfulTrackInvalidatesTheHeldLookup() = run {
        startLeg(0)
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate; provider.gateIgnoresCancellation = true
        val s = PlanServices.forLeg(legB, "BBB:2026-09-13", directory)
        val withPlatform = s.copy(journey = s.journey.copy(stops = s.journey.stops.mapIndexed { i, st -> if (i == 0) st.copy(platform = "3") else st }))
        // The lookup is the first caller (it gets the 429), the Track is the second (it gets the service).
        provider.detailSequence["BBB:2026-09-13"] = ArrayDeque(listOf({ throw ProviderError.RateLimited(null) }, { withPlatform }))
        arrive()
        waitUntil { provider.detailCalls.any { it.startsWith("BBB") } }
        val fill = model.platformFillJob
        model.returnHome()
        val track = scope.launch { model.trackLeg(journey, 2) }
        waitUntil { provider.detailCalls.count { it.startsWith("BBB") } == 2 }
        gate.complete(Unit); track.join(); fill?.join()
        assertEquals(SessionPhase.Confirming, model.phase)
        assertNull(model.matchBlockedUntil)                       // the invalidated lookup's 429 did not start a cooldown
        assertEquals(2, provider.detailCalls.count { it.startsWith("BBB") })
    }

    @Test fun aRateLimitInAStillValidLookupStartsTheCooldownAndHonoursRetryAfter() = run {
        provider.details["BBB:2026-09-13"] = { throw ProviderError.RateLimited(90) }
        startLeg(0); arrive()
        model.platformFillJob?.join()
        assertNotNull(model.matchBlockedUntil)
        assertFalse(model.canTrackLeg(clock.now()))
        clock.tick(60.0)
        assertFalse(model.canTrackLeg(clock.now()))               // Retry-After 90 beats the 20 s default
        clock.tick(31.0)
        assertTrue(model.canTrackLeg(clock.now()))
    }

    @Test fun aLateHttp429InAStillValidLookupAlsoStartsTheCooldown() = run {
        provider.details["BBB:2026-09-13"] = { throw ProviderError.Http(429) }
        startLeg(0); arrive()
        model.platformFillJob?.join()
        assertNotNull(model.matchBlockedUntil)
    }

    @Test fun theLookupDoesNothingWhileATrackMatchIsInFlight() = run {
        startLeg(0)
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate; provider.gateIgnoresCancellation = true
        arrive()                                                  // queues the lookup; it has not run yet
        model.returnHome()
        val opener = scope.launch {
            waitUntil { provider.detailCalls.any { it.startsWith("BBB") } }
            gate.complete(Unit)
        }
        model.trackLeg(journey, 2)                                // holds isMatching while the queued lookup could start
        opener.join()
        assertEquals(SessionPhase.Confirming, model.phase)
        assertEquals(1, provider.detailCalls.count { it.startsWith("BBB") })     // the Track's call only
    }

    @Test fun aLatePlatformIsNotWrittenToADifferentOfferWithTheSameIndex() = run {
        startLeg(0)
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate; provider.gateIgnoresCancellation = true
        val s = PlanServices.forLeg(legB, "BBB:2026-09-13", directory)
        provider.details["BBB:2026-09-13"] = { s.copy(journey = s.journey.copy(stops = s.journey.stops.mapIndexed { i, st -> if (i == 0) st.copy(platform = "3") else st })) }
        arrive()
        waitUntil { provider.detailCalls.any { it.startsWith("BBB") } }
        val fill = model.platformFillJob
        val legC = PlannedLeg.Train("BSK", "RDG", ServiceBuilder.time("09:00:00"), ServiceBuilder.time("09:40:00"), "SWR", "", "20260913_09:00_gb-national-rail_CCC_1")
        val other = PlanFixtures.journey(legA, PlanFixtures.change("WOK", 9), legB, PlanFixtures.change("BSK", 5), legC)
        progress.save(PlanProgress(other, 2))                     // same index 2, different journey
        model.reloadPlanStores()
        assertTrue(model.nextOffer?.journey?.id != journey.id)
        gate.complete(Unit); fill?.join()
        assertEquals(2, model.nextOffer?.legIndex)
        assertNull(model.nextOffer?.platform)
    }

    // Fix round 1

    @Test fun aMatchInFlightCannotOpenConfirmingAfterImOffAndReturnHome() = run {
        val gate = CompletableDeferred<Unit>()
        provider.detailGate = gate
        val first = scope.launch { model.trackLeg(journey, 0) }
        waitUntil { model.isMatching }
        model.imOff(); model.returnHome()
        assertEquals(SessionPhase.Selecting, model.phase)
        gate.complete(Unit); first.join()
        assertEquals(SessionPhase.Selecting, model.phase)
        assertNull(model.confirm); assertNull(model.followed)
        assertFalse(model.isMatching)
    }

    @Test fun changingThePairOnAFollowedConfirmSheetBringsTheOfferBack() = run {
        startLeg(0); arrive()
        model.returnHome()
        model.trackNextOffer()
        assertEquals(SessionPhase.Confirming, model.phase); assertNull(model.nextOffer)
        model.selectFrom(directory.station("RDG"))
        assertEquals(SessionPhase.Selecting, model.phase)
        assertEquals(2, model.nextOffer?.legIndex)
    }

    @Test fun stationNameFallsBackToTheCode() = run {
        assertEquals(directory.station("WAT")?.name, model.stationName("WAT"))
        assertEquals("ZZZ", model.stationName("ZZZ"))
    }

    @Test fun usePairFillsBothPlanStationsAndKeepsTheTime() = run {
        val at = Instant.parse("2026-12-23T08:00:00Z")
        model.setPlanWhen(PlanWhen.DepartAt(at))
        model.usePair(StationPair("WAT", "BSK"))
        assertEquals("WAT", model.planFrom?.id)
        assertEquals("BSK", model.planTo?.id)
        assertEquals(PlanWhen.DepartAt(at), model.planWhen)
        assertNull(model.from)
    }
}
