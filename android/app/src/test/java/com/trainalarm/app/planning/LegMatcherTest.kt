package com.trainalarm.app.planning

import com.trainalarm.app.provider.ProviderError
import com.trainalarm.app.provider.StationDirectory
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegMatcherTest {
    private val directory = StationDirectory.parse(File("src/main/assets/stations.json").readText(Charsets.UTF_8))
    private val provider = PlanProvider()
    private val dep = Instant.parse("2026-12-23T07:25:00Z")
    private val leg = PlannedLeg.Train("RDG", "PAD", dep, dep.plusSeconds(27 * 60), "GWR", "London Paddington", "20261223_07:25_gb-national-rail_W76844_1")
    private var nowInstant = Instant.parse("2026-12-23T06:00:00Z")
    private val matcher = LegMatcher(provider, directory) { nowInstant }
    private fun real(id: String = "W76844:2026-12-23", shift: Long = 0, arrivalShift: Long = 0) = PlanServices.forLeg(leg, id, directory, shift, arrivalShift)
    private fun row(id: String, offset: Long) = PlanServices.service(id, directory, Triple("RDG", null, dep.plusSeconds(offset)))
    private fun match(l: PlannedLeg.Train = leg, maxCandidates: Int = LegMatcher.CANDIDATE_CAP) = runBlocking { matcher.match(l, maxCandidates) }
    private fun thrown(): Throwable? = try { match(); null } catch (e: Throwable) { e }

    @Test fun theTripIdUidBecomesAServiceId() {
        assertEquals("W76844:2026-12-23", LegMatcher.serviceId("20261223_07:25_gb-national-rail_W76844_1"))
        assertNull(LegMatcher.serviceId("garbage"))
        assertNull(LegMatcher.serviceId("2026122_07:25_x_W1_1"))
    }

    @Test fun theUidRouteMatchesWithOneCallAndNoBoardAndAsksForTheLondonDay() {
        provider.details["W76844:2026-12-23"] = { real() }
        assertEquals(LegMatch.Matched(real()), match())
        assertEquals(listOf("W76844:2026-12-23"), provider.detailCalls)
        assertEquals(listOf(LocalDate.of(2026, 12, 23)), provider.detailDates)
        assertTrue(provider.boardCalls.isEmpty())
    }

    @Test fun aUidServiceThatDoesNotCallAtBothEndsFallsBackToTheBoard() {
        provider.details["W76844:2026-12-23"] = { real(arrivalShift = 600) }
        provider.boardResult = { listOf(row("X1:2026-12-23", 0)) }
        provider.details["X1:2026-12-23"] = { real("X1:2026-12-23") }
        assertEquals(LegMatch.Matched(real("X1:2026-12-23")), match())
        assertEquals(1, provider.boardCalls.size)
    }

    @Test fun aUid404FallsThroughToTheBoardAndDisablesTheUidRouteForTheSession() {
        provider.boardResult = { listOf(row("B1", 30)) }
        provider.details["B1"] = { real("B1", shift = 30) }
        assertEquals(LegMatch.Matched(real("B1", shift = 30)), match())
        assertTrue(matcher.uidRouteDisabled)
        assertEquals(listOf("W76844:2026-12-23", "B1"), provider.detailCalls)
        match()
        assertEquals(listOf("W76844:2026-12-23", "B1", "B1"), provider.detailCalls)      // no second UID call
    }

    @Test fun aNon404UidFailureDoesNotDisableTheUidRoute() {
        provider.details["W76844:2026-12-23"] = { throw ProviderError.Network("offline") }
        match()
        assertFalse(matcher.uidRouteDisabled)
    }

    @Test fun theBoardRequestNeverAsksForThePastAndFiltersByDestination() {
        nowInstant = dep.minusSeconds(60)
        match()
        assertEquals(Triple("RDG", nowInstant, "PAD"), provider.boardCalls.first())
        nowInstant = dep.minusSeconds(3600)
        match()
        assertEquals(dep.minusSeconds(120), provider.boardCalls.last().second)
    }

    @Test fun onlyTheThreeClosestCandidatesWithinAMinuteAreVerifiedSoAMatchCostsAtMostFiveCalls() {
        provider.boardResult = { listOf(50L, -10L, 30L, 5L, 70L).mapIndexed { i, o -> row("C$i", o) } }
        assertEquals(LegMatch.NotFound, match())
        assertEquals(listOf("C3", "C1", "C2"), provider.detailCalls.filter { it.startsWith("C") })
        assertEquals(5, provider.totalCalls)
    }

    @Test fun maxCandidatesLimitsTheVerifications() {
        provider.boardResult = { listOf(row("C0", 5), row("C1", 10)) }
        match(maxCandidates = 1)
        assertEquals(listOf("C0"), provider.detailCalls.filter { it.startsWith("C") })
    }

    @Test fun anArrivalMoreThanAMinuteOffRejectsTheCandidate() {
        provider.boardResult = { listOf(row("D", 0)) }
        provider.details["D"] = { real("D", arrivalShift = 61) }
        assertEquals(LegMatch.NotFound, match())
        provider.details["D"] = { real("D", arrivalShift = 60) }
        assertEquals(LegMatch.Matched(real("D", arrivalShift = 60)), match())
    }

    @Test fun rateLimitingPropagatesFromEitherRoute() {
        provider.details["W76844:2026-12-23"] = { throw ProviderError.RateLimited(30) }
        assertEquals(30L, (thrown() as ProviderError.RateLimited).retryAfterSeconds)
        provider.details["W76844:2026-12-23"] = { throw ProviderError.Http(429) }
        assertEquals(429, (thrown() as ProviderError.Http).code)
        provider.details.clear()
        provider.boardResult = { throw ProviderError.RateLimited(null) }
        assertTrue(thrown() is ProviderError.RateLimited)
    }

    @Test fun cancellationPropagates() {
        provider.details["W76844:2026-12-23"] = { throw CancellationException("x") }
        assertTrue(thrown() is CancellationException)
    }

    @Test fun aBoardFailureThatIsNotRateLimitingIsNotFoundNotAnError() {
        provider.boardResult = { throw ProviderError.Network("offline") }
        assertEquals(LegMatch.NotFound, match())
    }

    @Test fun anotherDayMakesNoRequests() {
        val tomorrow = leg.copy(departure = dep.plusSeconds(86_400), arrival = leg.arrival.plusSeconds(86_400), tripId = "20261224_07:25_gb-national-rail_W76844_1")
        assertEquals(LegMatch.NotToday, match(tomorrow))
        assertEquals(0, provider.totalCalls)
    }

    @Test fun aTrainThatHasAlreadyLeftIsNotFoundWithoutRequests() {
        nowInstant = dep.plusSeconds(61)
        assertEquals(LegMatch.NotFound, match())
        assertEquals(0, provider.totalCalls)
        nowInstant = dep.plusSeconds(60)
        match()
        assertTrue(provider.totalCalls > 0)
    }

    @Test fun todayIsDecidedInLondonNotUtc() {
        val summerDep = Instant.parse("2026-06-23T23:30:00Z")        // 00:30 BST on the 24th
        val l = leg.copy(departure = summerDep, arrival = summerDep.plusSeconds(1500), tripId = "x")
        nowInstant = Instant.parse("2026-06-23T23:00:00Z")
        assertNotEquals(LegMatch.NotToday, match(l))
        nowInstant = Instant.parse("2026-06-23T10:00:00Z")
        assertEquals(LegMatch.NotToday, match(l))
    }
}
